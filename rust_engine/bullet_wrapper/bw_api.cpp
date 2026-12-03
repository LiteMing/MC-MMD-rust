/**
 * Bullet3 C Wrapper 实现
 * 
 * 将 Bullet3 C++ API 封装为纯 C 接口，供 Rust FFI 调用。
 */

#include "bw_api.h"

#include <atomic>
#include <algorithm>

/* 
 * Bullet3 classes override operator new (btAlignedAlloc), 
 * so std::nothrow placement new is not available.
 * On MSVC (/EHsc), use try-catch to handle allocation failure.
 * On other platforms (-fno-exceptions), OOM will abort.
 */
#if defined(_MSC_VER) || defined(__cpp_exceptions) || defined(__EXCEPTIONS)
  #define BW_TRY try {
  #define BW_CATCH_NULL } catch (...) { return nullptr; }
#else
  #define BW_TRY
  #define BW_CATCH_NULL
#endif

// LinearMath
#include "LinearMath/btDefaultMotionState.h"
#include "LinearMath/btAlignedAllocator.h"

// Collision
#include "BulletCollision/BroadphaseCollision/btDbvtBroadphase.h"
#include "BulletCollision/CollisionDispatch/btDefaultCollisionConfiguration.h"
#include "BulletCollision/CollisionDispatch/btCollisionDispatcher.h"
#include "BulletCollision/CollisionShapes/btSphereShape.h"
#include "BulletCollision/CollisionShapes/btBoxShape.h"
#include "BulletCollision/CollisionShapes/btCapsuleShape.h"

// Dynamics
#include "BulletDynamics/Dynamics/btDiscreteDynamicsWorld.h"
#include "BulletDynamics/Dynamics/btRigidBody.h"
#include "BulletDynamics/ConstraintSolver/btSequentialImpulseConstraintSolver.h"
#include "BulletDynamics/ConstraintSolver/btGeneric6DofSpringConstraint.h"

/* ===== 分配计数器（原子操作，线程安全） ===== */

static std::atomic<int> g_alloc_worlds{0};
static std::atomic<int> g_alloc_shapes{0};
static std::atomic<int> g_alloc_rigid_bodies{0};
static std::atomic<int> g_alloc_constraints{0};
static std::atomic<int> g_alloc_motion_states{0};

BW_AllocStats bw_get_alloc_stats(void) {
    BW_AllocStats s;
    s.worlds        = g_alloc_worlds.load(std::memory_order_relaxed);
    s.shapes        = g_alloc_shapes.load(std::memory_order_relaxed);
    s.rigid_bodies  = g_alloc_rigid_bodies.load(std::memory_order_relaxed);
    s.constraints   = g_alloc_constraints.load(std::memory_order_relaxed);
    s.motion_states = g_alloc_motion_states.load(std::memory_order_relaxed);
    return s;
}

/* ===== 辅助：列主序 float[16] ↔ btTransform ===== */

static btTransform mat4_to_bt(const float* m) {
    // 输入: 列主序 4x4 (OpenGL/glam 格式)
    // m[0..3] = col0, m[4..7] = col1, m[8..11] = col2, m[12..15] = col3
    btMatrix3x3 basis(
        m[0], m[4], m[8],   // row 0
        m[1], m[5], m[9],   // row 1
        m[2], m[6], m[10]   // row 2
    );
    btVector3 origin(m[12], m[13], m[14]);
    return btTransform(basis, origin);
}

static void bt_to_mat4(const btTransform& t, float* m) {
    // 输出: 列主序 4x4
    const btMatrix3x3& b = t.getBasis();
    const btVector3& o = t.getOrigin();
    // col 0
    m[0]  = b[0][0]; m[1]  = b[1][0]; m[2]  = b[2][0]; m[3]  = 0.0f;
    // col 1
    m[4]  = b[0][1]; m[5]  = b[1][1]; m[6]  = b[2][1]; m[7]  = 0.0f;
    // col 2
    m[8]  = b[0][2]; m[9]  = b[1][2]; m[10] = b[2][2]; m[11] = 0.0f;
    // col 3
    m[12] = o[0];    m[13] = o[1];    m[14] = o[2];    m[15] = 1.0f;
}

/* ===== 物理世界 ===== */

struct BW_World {
    btDefaultCollisionConfiguration* config;
    btCollisionDispatcher* dispatcher;
    btDbvtBroadphase* broadphase;
    btSequentialImpulseConstraintSolver* solver;
    btDiscreteDynamicsWorld* world;
};

BW_World* bw_world_create(float gravity_x, float gravity_y, float gravity_z, int solver_iterations) {
    BW_TRY
    BW_World* w = new BW_World();
    w->config     = new btDefaultCollisionConfiguration();
    w->dispatcher = new btCollisionDispatcher(w->config);
    w->broadphase = new btDbvtBroadphase();
    w->solver     = new btSequentialImpulseConstraintSolver();
    w->world      = new btDiscreteDynamicsWorld(
        w->dispatcher, w->broadphase, w->solver, w->config);
    btContactSolverInfo& solverInfo = w->world->getSolverInfo();
    solverInfo.m_splitImpulse = 1;
    solverInfo.m_splitImpulsePenetrationThreshold = btScalar(-0.015);
    solverInfo.m_splitImpulseTurnErp = btScalar(0.1);
    solverInfo.m_numIterations = std::max(12, std::min(solver_iterations, 24));
    solverInfo.m_erp = btScalar(0.2);
    solverInfo.m_erp2 = btScalar(0.2);
    solverInfo.m_globalCfm = btScalar(1e-4);
    solverInfo.m_solverMode |= SOLVER_USE_WARMSTARTING
        | SOLVER_USE_2_FRICTION_DIRECTIONS | SOLVER_SIMD;
    w->world->setGravity(btVector3(gravity_x, gravity_y, gravity_z));
    g_alloc_worlds.fetch_add(1, std::memory_order_relaxed);
    return w;
    BW_CATCH_NULL
}

void bw_world_destroy(BW_World* w) {
    if (!w) return;
    delete w->world;
    delete w->solver;
    delete w->broadphase;
    delete w->dispatcher;
    delete w->config;
    delete w;
    g_alloc_worlds.fetch_sub(1, std::memory_order_relaxed);
}

void bw_world_step(BW_World* w, float dt, int max_substeps, float fixed_dt) {
    if (!w) return;
    w->world->stepSimulation(dt, max_substeps, fixed_dt);
}

void bw_world_reset_contacts(BW_World* w) {
    if (!w) return;
    const auto& objects = w->world->getCollisionObjectArray();
    for (int i = 0; i < objects.size(); ++i) {
        w->world->refreshBroadphaseProxy(objects[i]);
    }
    for (int i = 0; i < w->world->getNumConstraints(); ++i) {
        w->world->getConstraint(i)->internalSetAppliedImpulse(btScalar(0));
    }
    w->solver->reset();
}

void bw_world_set_gravity(BW_World* w, float x, float y, float z) {
    if (!w) return;
    w->world->setGravity(btVector3(x, y, z));
}

void bw_world_set_solver_iterations(BW_World* w, int solver_iterations) {
    if (!w) return;
    w->world->getSolverInfo().m_numIterations = std::max(12, std::min(solver_iterations, 24));
}

void bw_world_add_rigid_body(BW_World* w, BW_RigidBody* rb, int group, int mask) {
    if (!w || !rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    w->world->addRigidBody(body, group, mask);
}

void bw_world_remove_rigid_body(BW_World* w, BW_RigidBody* rb) {
    if (!w || !rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    w->world->removeRigidBody(body);
}

void bw_world_anchor_rigid_body_position(BW_World* w, BW_RigidBody* rb,
                                         float x, float y, float z) {
    if (!w || !rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform transform = body->getWorldTransform();
    transform.setOrigin(btVector3(x, y, z));
    body->setCenterOfMassTransform(transform);
    body->setInterpolationWorldTransform(transform);
    body->setLinearVelocity(btVector3(0, 0, 0));
    body->setInterpolationLinearVelocity(btVector3(0, 0, 0));
    body->setInterpolationAngularVelocity(body->getAngularVelocity());
    body->getMotionState()->setWorldTransform(transform);
    body->activate(true);
    w->world->updateSingleAabb(body);
}

void bw_world_release_rigid_body_at(BW_World* w, BW_RigidBody* rb, const float* matrix4x4) {
    if (!w || !rb || !matrix4x4) return;
    auto* body = (btRigidBody*)rb;
    bw_rigid_body_reset_transform(rb, matrix4x4);
    w->world->refreshBroadphaseProxy(body);
    for (int i = 0; i < body->getNumConstraintRefs(); ++i) {
        body->getConstraintRef(i)->internalSetAppliedImpulse(btScalar(0));
    }
}

void bw_world_set_static_box(BW_World* w, BW_RigidBody* rb, const float* matrix4x4,
                             float hx, float hy, float hz, bool update_size, bool in_world) {
    auto* body = (btRigidBody*)rb;
    if (update_size) {
        auto* box = static_cast<btBoxShape*>(body->getCollisionShape());
        box->setLocalScaling(btVector3(hx, hy, hz));
        box->setMargin(btMin(btScalar(0.02), btMin(hx, btMin(hy, hz)) * btScalar(0.1)));
    }
    // Static terrain has no velocity even as its coordinates change with the model's local frame.
    bw_rigid_body_reset_transform(rb, matrix4x4);
    body->forceActivationState(ISLAND_SLEEPING);
    if (in_world) w->world->updateSingleAabb(body);
}

bool bw_world_has_broadphase_pair(BW_World* w, BW_RigidBody* a, BW_RigidBody* b) {
    auto* left = ((btRigidBody*)a)->getBroadphaseHandle();
    auto* right = ((btRigidBody*)b)->getBroadphaseHandle();
    return left && right && w->broadphase->getOverlappingPairCache()->findPair(left, right) != nullptr;
}

struct BW_PenetrationCheck final : btCollisionWorld::ContactResultCallback {
    explicit BW_PenetrationCheck(float minimum_depth) : min_depth(minimum_depth) {}

    btScalar min_depth;
    bool penetrates = false;
    btScalar depth = 0;

    btScalar addSingleResult(
        btManifoldPoint& point,
        const btCollisionObjectWrapper*, int, int,
        const btCollisionObjectWrapper*, int, int) override {
        depth = btMax(depth, -point.getDistance());
        if (point.getDistance() < -min_depth) penetrates = true;
        return btScalar(0);
    }
};

bool bw_world_pair_has_penetration(BW_World* w, BW_RigidBody* a, BW_RigidBody* b, float min_depth) {
    if (!w || !a || !b || a == b) return false;
    // A negative depth tolerance lets callers include near-touching contact
    // points, which is useful when choosing softer joint stop compliance.
    BW_PenetrationCheck check{btScalar(min_depth)};
    w->world->contactPairTest((btCollisionObject*)a, (btCollisionObject*)b, check);
    return check.penetrates;
}

static bool aabb_overlaps_sphere(const btCollisionShape& shape, const btTransform& pose,
                                 const btVector3& center, float radius) {
    btVector3 min_bound, max_bound;
    shape.getAabb(pose, min_bound, max_bound);
    for (int axis = 0; axis < 3; ++axis) {
        if (center[axis] < min_bound[axis] - radius || center[axis] > max_bound[axis] + radius) return false;
    }
    return true;
}

bool bw_rigid_body_aabb_overlaps_sphere(BW_RigidBody* body, const float* body_matrix,
                                       const float* center, float radius) {
    const auto* shape = ((btRigidBody*)body)->getCollisionShape();
    return aabb_overlaps_sphere(*shape, mat4_to_bt(body_matrix), btVector3(center[0], center[1], center[2]), radius);
}

float bw_world_sphere_penetration(BW_World* w, const float* center, float radius,
                                 BW_RigidBody* body, const float* body_matrix) {
    if (!w || !body || radius <= 0) return 0;
    const btVector3 probe_center(center[0], center[1], center[2]);
    const btTransform body_pose = mat4_to_bt(body_matrix);
    auto* shape = ((btRigidBody*)body)->getCollisionShape();
    if (!aabb_overlaps_sphere(*shape, body_pose, probe_center, radius)) return 0;
    btSphereShape sphere(radius);
    btCollisionObject probe, target;
    probe.setCollisionShape(&sphere);
    probe.setWorldTransform(btTransform(btQuaternion::getIdentity(), probe_center));
    target.setCollisionShape(shape);
    target.setWorldTransform(body_pose);
    BW_PenetrationCheck check{0};
    w->world->contactPairTest(&probe, &target, check);
    return check.depth;
}

void bw_world_add_constraint(BW_World* w, BW_Constraint* c, bool disable_collision) {
    if (!w || !c) return;
    btTypedConstraint* constraint = (btTypedConstraint*)c;
    w->world->addConstraint(constraint, disable_collision);
}

void bw_world_remove_constraint(BW_World* w, BW_Constraint* c) {
    if (!w || !c) return;
    btTypedConstraint* constraint = (btTypedConstraint*)c;
    w->world->removeConstraint(constraint);
}

void bw_rigid_body_ignore_pair(BW_RigidBody* a, BW_RigidBody* b) {
    if (!a || !b || a == b) return;
    auto* left = (btRigidBody*)a;
    auto* right = (btRigidBody*)b;
    left->setIgnoreCollisionCheck(right, true);
    right->setIgnoreCollisionCheck(left, true);
}

/* ===== 碰撞形状 ===== */

BW_Shape* bw_shape_sphere(float radius) {
    BW_TRY
    auto* s = new btSphereShape(radius);
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (BW_Shape*)s;
    BW_CATCH_NULL
}

BW_Shape* bw_shape_box(float hx, float hy, float hz) {
    BW_TRY
    auto* s = new btBoxShape(btVector3(hx, hy, hz));
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (BW_Shape*)s;
    BW_CATCH_NULL
}

BW_Shape* bw_shape_capsule(float radius, float height) {
    BW_TRY
    auto* s = new btCapsuleShape(radius, height);
    g_alloc_shapes.fetch_add(1, std::memory_order_relaxed);
    return (BW_Shape*)s;
    BW_CATCH_NULL
}

void bw_shape_destroy(BW_Shape* shape) {
    if (!shape) return;
    delete (btCollisionShape*)shape;
    g_alloc_shapes.fetch_sub(1, std::memory_order_relaxed);
}

/* ===== 刚体 ===== */

BW_RigidBody* bw_rigid_body_create(const BW_RigidBodyInfo* info) {
    if (!info || !info->shape) return nullptr;
    BW_TRY
    btCollisionShape* shape = (btCollisionShape*)info->shape;
    btTransform startTransform = mat4_to_bt(info->initial_transform);
    
    btVector3 localInertia(0, 0, 0);
    float mass = info->is_kinematic ? 0.0f : info->mass;
    if (mass > 0.0f) {
        shape->calculateLocalInertia(mass, localInertia);
    }
    
    btDefaultMotionState* motionState = new btDefaultMotionState(startTransform);
    g_alloc_motion_states.fetch_add(1, std::memory_order_relaxed);
    
    btRigidBody::btRigidBodyConstructionInfo rbInfo(mass, motionState, shape, localInertia);
    rbInfo.m_linearDamping = info->linear_damping;
    rbInfo.m_angularDamping = info->angular_damping;
    rbInfo.m_friction = info->friction;
    rbInfo.m_restitution = info->restitution;
    rbInfo.m_additionalDamping = info->additional_damping;
    
    btRigidBody* body = new btRigidBody(rbInfo);
    
    if (info->is_kinematic) {
        body->setCollisionFlags(
            body->getCollisionFlags() | btCollisionObject::CF_KINEMATIC_OBJECT);
        body->setActivationState(DISABLE_DEACTIVATION);
    } else if (info->disable_deactivation) {
        body->setActivationState(DISABLE_DEACTIVATION);
    }
    
    if (info->no_contact_response) {
        body->setCollisionFlags(
            body->getCollisionFlags() | btCollisionObject::CF_NO_CONTACT_RESPONSE);
    }
    
    g_alloc_rigid_bodies.fetch_add(1, std::memory_order_relaxed);
    return (BW_RigidBody*)body;
    BW_CATCH_NULL
}

void bw_rigid_body_destroy(BW_RigidBody* rb) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    if (body->getMotionState()) {
        delete body->getMotionState();
        g_alloc_motion_states.fetch_sub(1, std::memory_order_relaxed);
    }
    delete body;
    g_alloc_rigid_bodies.fetch_sub(1, std::memory_order_relaxed);
}

void bw_rigid_body_get_transform(BW_RigidBody* rb, float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    bt_to_mat4(t, matrix4x4);
}

void bw_rigid_body_get_simulated_transform(BW_RigidBody* rb, float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    auto* body = (btRigidBody*)rb;
    bt_to_mat4(body->getWorldTransform(), matrix4x4);
}

void bw_rigid_body_set_transform(BW_RigidBody* rb, const float* matrix4x4) {
    bw_rigid_body_reset_transform(rb, matrix4x4);
}

// Carry a moving attachment frame while preserving its simulated motion.
void bw_rigid_body_transport(BW_RigidBody* rb, const float* delta4x4) {
    if (!rb || !delta4x4) return;
    auto* body = (btRigidBody*)rb;
    const btTransform delta = mat4_to_bt(delta4x4);
    const btTransform pose = delta * body->getWorldTransform();
    const btTransform interpolation = delta * body->getInterpolationWorldTransform();
    const btVector3 interpLinear = delta.getBasis() * body->getInterpolationLinearVelocity();
    const btVector3 interpAngular = delta.getBasis() * body->getInterpolationAngularVelocity();
    body->setCenterOfMassTransform(pose);
    body->setLinearVelocity(delta.getBasis() * body->getLinearVelocity());
    body->setAngularVelocity(delta.getBasis() * body->getAngularVelocity());
    body->setInterpolationWorldTransform(interpolation);
    body->setInterpolationLinearVelocity(interpLinear);
    body->setInterpolationAngularVelocity(interpAngular);
    body->getMotionState()->setWorldTransform(pose);
    body->activate(true);
}

void bw_rigid_body_set_kinematic_transform(BW_RigidBody* rb, const float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    auto* body = (btRigidBody*)rb;
    body->setInterpolationWorldTransform(body->getWorldTransform());
    const btTransform target = mat4_to_bt(matrix4x4);
    body->setWorldTransform(target);
    body->getMotionState()->setWorldTransform(target);
}

void bw_rigid_body_reset_transform(BW_RigidBody* rb, const float* matrix4x4) {
    if (!rb || !matrix4x4) return;
    auto* body = (btRigidBody*)rb;
    const btTransform transform = mat4_to_bt(matrix4x4);
    const btVector3 zero(0, 0, 0);
    body->setLinearVelocity(zero);
    body->setAngularVelocity(zero);
    body->setCenterOfMassTransform(transform);
    body->setInterpolationWorldTransform(transform);
    body->setInterpolationLinearVelocity(zero);
    body->setInterpolationAngularVelocity(zero);
    body->setHitFraction(btScalar(1));
    body->getMotionState()->setWorldTransform(transform);
    body->clearForces();
    body->activate(true);
}

void bw_rigid_body_get_position(BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    const btVector3& o = t.getOrigin();
    if (x) *x = o.x();
    if (y) *y = o.y();
    if (z) *z = o.z();
}

void bw_rigid_body_get_rotation(BW_RigidBody* rb, float* x, float* y, float* z, float* w) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    btTransform t;
    body->getMotionState()->getWorldTransform(t);
    btQuaternion q = t.getRotation();
    if (x) *x = q.x();
    if (y) *y = q.y();
    if (z) *z = q.z();
    if (w) *w = q.w();
}

void bw_rigid_body_set_linear_velocity(BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setLinearVelocity(btVector3(x, y, z));
}

void bw_rigid_body_set_angular_velocity(BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setAngularVelocity(btVector3(x, y, z));
}

void bw_rigid_body_get_linear_velocity(BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    const btVector3& v = body->getLinearVelocity();
    if (x) *x = v.x();
    if (y) *y = v.y();
    if (z) *z = v.z();
}

void bw_rigid_body_get_angular_velocity(BW_RigidBody* rb, float* x, float* y, float* z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    const btVector3& v = body->getAngularVelocity();
    if (x) *x = v.x();
    if (y) *y = v.y();
    if (z) *z = v.z();
}

void bw_rigid_body_set_damping(BW_RigidBody* rb, float linear, float angular) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setDamping(linear, angular);
}

void bw_rigid_body_set_friction(BW_RigidBody* rb, float friction) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setFriction(friction);
}

void bw_rigid_body_set_restitution(BW_RigidBody* rb, float restitution) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setRestitution(restitution);
}

void bw_rigid_body_set_activation_state(BW_RigidBody* rb, int state) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->setActivationState(state);
}

void bw_rigid_body_force_activation_state(BW_RigidBody* rb, int state) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->forceActivationState(state);
}

void bw_rigid_body_set_kinematic(BW_RigidBody* rb, bool kinematic) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    int flags = body->getCollisionFlags();
    if (kinematic) {
        flags |= btCollisionObject::CF_KINEMATIC_OBJECT;
    } else {
        flags &= ~btCollisionObject::CF_KINEMATIC_OBJECT;
    }
    body->setCollisionFlags(flags);
    body->setActivationState(DISABLE_DEACTIVATION);
}

float bw_rigid_body_get_mass(BW_RigidBody* rb) {
    if (!rb) return 0.0f;
    btRigidBody* body = (btRigidBody*)rb;
    float inv = body->getInvMass();
    return (inv > 0.0f) ? (1.0f / inv) : 0.0f;
}

void bw_rigid_body_clear_forces(BW_RigidBody* rb) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->clearForces();
}

void bw_rigid_body_apply_central_force(BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->applyCentralForce(btVector3(x, y, z));
}

void bw_rigid_body_apply_torque(BW_RigidBody* rb, float x, float y, float z) {
    if (!rb) return;
    btRigidBody* body = (btRigidBody*)rb;
    body->applyTorque(btVector3(x, y, z));
}

/* ===== 6DOF 弹簧约束 ===== */

BW_Constraint* bw_6dof_spring_create(
    BW_RigidBody* a, BW_RigidBody* b,
    const float* frame_a_4x4, const float* frame_b_4x4,
    bool use_linear_ref_a)
{
    if (!a || !b || !frame_a_4x4 || !frame_b_4x4) return nullptr;
    
    btRigidBody* bodyA = (btRigidBody*)a;
    btRigidBody* bodyB = (btRigidBody*)b;
    btTransform frameA = mat4_to_bt(frame_a_4x4);
    btTransform frameB = mat4_to_bt(frame_b_4x4);
    
    BW_TRY
    btGeneric6DofSpringConstraint* constraint = new btGeneric6DofSpringConstraint(
        *bodyA, *bodyB, frameA, frameB, use_linear_ref_a);
    g_alloc_constraints.fetch_add(1, std::memory_order_relaxed);
    return (BW_Constraint*)constraint;
    BW_CATCH_NULL
}

void bw_constraint_destroy(BW_Constraint* c) {
    if (!c) return;
    delete (btTypedConstraint*)c;
    g_alloc_constraints.fetch_sub(1, std::memory_order_relaxed);
}

void bw_6dof_spring_set_linear_lower_limit(BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setLinearLowerLimit(btVector3(x, y, z));
}

void bw_6dof_spring_set_linear_upper_limit(BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setLinearUpperLimit(btVector3(x, y, z));
}

void bw_6dof_spring_set_angular_lower_limit(BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setAngularLowerLimit(btVector3(x, y, z));
}

void bw_6dof_spring_set_angular_upper_limit(BW_Constraint* c, float x, float y, float z) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setAngularUpperLimit(btVector3(x, y, z));
}

void bw_6dof_spring_enable_spring(BW_Constraint* c, int index, bool on) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->enableSpring(index, on);
}

void bw_6dof_spring_set_stiffness(BW_Constraint* c, int index, float stiffness) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setStiffness(index, stiffness);
}

void bw_6dof_spring_set_damping(BW_Constraint* c, int index, float damping) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setDamping(index, damping);
}

void bw_6dof_spring_set_equilibrium_point(BW_Constraint* c) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setEquilibriumPoint();
}

void bw_6dof_spring_set_param(BW_Constraint* c, int param, float value, int axis) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setParam(param, value, axis);
}

void bw_6dof_spring_use_frame_offset(BW_Constraint* c, bool on) {
    if (!c) return;
    btGeneric6DofSpringConstraint* con = (btGeneric6DofSpringConstraint*)c;
    con->setUseFrameOffset(on);
}
