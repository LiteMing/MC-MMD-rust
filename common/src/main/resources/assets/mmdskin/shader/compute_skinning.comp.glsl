#version 430 core
layout(local_size_x = 256) in;

// 输入数据（只读）
layout(std430, binding = 0) readonly buffer OriginalPositions {
    float origPositions[];
};
layout(std430, binding = 1) readonly buffer OriginalNormals {
    float origNormals[];
};
layout(std430, binding = 2) readonly buffer BoneIndicesBuffer {
    int boneIndices[];
};
layout(std430, binding = 3) readonly buffer BoneWeightsBuffer {
    float boneWeights[];
};
layout(std430, binding = 4) readonly buffer BoneMatrices {
    mat4 boneMatrices[];
};
// 顶点 Morph 数据（只读，按顶点压缩的稀疏 CSR 布局）：
// [0 .. VertexCount] 为每顶点的起始/结束条目索引，[VertexCount + 1 ..] 为每条 4 uint: (morphIdx, dx_bits, dy_bits, dz_bits)
layout(std430, binding = 5) readonly buffer MorphOffsets {
    uint morphOffsets[];
};
layout(std430, binding = 6) readonly buffer MorphWeights {
    float morphWeights[];
};
// 输出数据（写入）
layout(std430, binding = 7) writeonly buffer SkinnedPositions {
    float skinnedPositions[];
};
layout(std430, binding = 8) writeonly buffer SkinnedNormals {
    float skinnedNormals[];
};
// UV Morph 数据（只读）
layout(std430, binding = 9) readonly buffer OriginalUVs {
    float origUVs[];
};
// [0 .. VertexCount] 为每顶点的起始/结束条目索引，[VertexCount + 1 ..] 为每条 3 uint: (morphIdx, du_bits, dv_bits)
layout(std430, binding = 10) readonly buffer UvMorphOffsets {
    uint uvMorphOffsets[];
};
layout(std430, binding = 11) readonly buffer UvMorphWeights {
    float uvMorphWeights[];
};
// 蒙皮后 UV（写入）
layout(std430, binding = 12) writeonly buffer SkinnedUVs {
    float skinnedUVs[];
};
// 防穿模代理胶囊数据（只读）：每个胶囊 2 个 vec4 -> [p0.xyz, radius], [p1.xyz, group_f32]
layout(std430, binding = 13) readonly buffer ColliderData {
    vec4 colliderData[];
};
// 每顶点防穿模掩码（只读）：bits 0..15=groupMask, 16..23=pushWeight, 24..31=restAllowance
layout(std430, binding = 14) readonly buffer VertexColliderMasks {
    uint vertexColliderMasks[];
};
uniform int VertexCount;
uniform int MorphCount;
uniform int MaxBones;
uniform int UvMorphCount;
uniform int ColliderCount;
uniform vec4 PinchCenterStrength;
uniform vec4 PinchNormalHalfGap;
uniform vec4 PinchAxisFingerRadius;
uniform vec4 PinchParams;

vec4 boneQuaternion(mat4 m) {
    vec3 x = normalize(m[0].xyz), y = normalize(m[1].xyz), z = normalize(m[2].xyz);
    float trace = x.x + y.y + z.z;
    if (trace > 0.0) {
        float s = 2.0 * sqrt(1.0 + trace);
        return normalize(vec4(vec3(y.z - z.y, z.x - x.z, x.y - y.x) / s, 0.25 * s));
    }
    if (x.x > y.y && x.x > z.z) {
        float s = 2.0 * sqrt(1.0 + x.x - y.y - z.z);
        return normalize(vec4(0.25 * s, (y.x + x.y) / s, (z.x + x.z) / s, (y.z - z.y) / s));
    }
    if (y.y > z.z) {
        float s = 2.0 * sqrt(1.0 + y.y - x.x - z.z);
        return normalize(vec4((y.x + x.y) / s, 0.25 * s, (z.y + y.z) / s, (z.x - x.z) / s));
    }
    float s = 2.0 * sqrt(1.0 + z.z - x.x - y.y);
    return normalize(vec4((z.x + x.z) / s, (z.y + y.z) / s, 0.25 * s, (x.y - y.x) / s));
}

vec4 blendBoneRotation(vec4 a, vec4 b, float t) {
    float similarity = dot(a, b);
    if (similarity < 0.0) b = -b;
    similarity = clamp(abs(similarity), 0.0, 1.0);
    if (similarity > 0.9995) return normalize(mix(a, b, t));
    float angle = acos(similarity);
    return normalize(a * sin((1.0 - t) * angle) + b * sin(t * angle));
}

vec3 rotateBoneVector(vec4 q, vec3 v) {
    vec3 crossTerm = 2.0 * cross(q.xyz, v);
    return v + crossTerm * q.w + cross(q.xyz, crossTerm);
}

vec3 weightVector(uint i) {
    return vec3(boneWeights[i], boneWeights[i + 1u], boneWeights[i + 2u]);
}

void main() {
    uint vid = gl_GlobalInvocationID.x;
    if (vid >= VertexCount) return;

    uint base3 = vid * 3;
    uint base4 = vid * 4;
    uint base2 = vid * 2;

    // 读取原始位置和法线
    vec3 pos = vec3(origPositions[base3], origPositions[base3 + 1], origPositions[base3 + 2]);
    vec3 nor = vec3(origNormals[base3], origNormals[base3 + 1], origNormals[base3 + 2]);

    // 应用顶点 Morph 偏移（稀疏 CSR：仅遍历影响当前顶点的非零 Morph，无 128 上限）
    if (MorphCount > 0) {
        uint start = morphOffsets[vid];
        uint end = morphOffsets[vid + 1u];
        uint dataBase = uint(VertexCount) + 1u;
        for (uint e = start; e < end; e++) {
            uint entryIdx = dataBase + e * 4u;
            uint m = morphOffsets[entryIdx];
            if (m < uint(MorphCount)) {
                float w = morphWeights[m];
                if (abs(w) > 0.001) {
                    pos.x += uintBitsToFloat(morphOffsets[entryIdx + 1u]) * w;
                    pos.y += uintBitsToFloat(morphOffsets[entryIdx + 2u]) * w;
                    pos.z += uintBitsToFloat(morphOffsets[entryIdx + 3u]) * w;
                }
            }
        }
    }

    // 读取骨骼数据
    ivec4 bi = ivec4(
            boneIndices[base4], boneIndices[base4 + 1],
            boneIndices[base4 + 2], boneIndices[base4 + 3]
    );
    vec4 bw = vec4(
            boneWeights[base4], boneWeights[base4 + 1],
            boneWeights[base4 + 2], boneWeights[base4 + 3]
    );

    // 计算蒙皮矩阵（归一化权重）
    float totalWeight = 0.0;
    for (int i = 0; i < 4; i++) {
        if (bi[i] >= 0 && bi[i] < MaxBones) {
            totalWeight += bw[i];
        }
    }

    mat4 skinMatrix = mat4(0.0);
    if (totalWeight > 0.001) {
        float invWeight = 1.0 / totalWeight;
        for (int i = 0; i < 4; i++) {
            if (bi[i] >= 0 && bi[i] < MaxBones && bw[i] > 0.0) {
                skinMatrix += boneMatrices[bi[i]] * (bw[i] * invWeight);
            }
        }
    } else {
        skinMatrix = mat4(1.0);
    }

    // 应用蒙皮变换
    vec4 skinnedPos = skinMatrix * vec4(pos, 1.0);
    mat3 normalMat = mat3(skinMatrix);
    vec3 skinnedNor = normalize(normalMat * nor);
    // The optional tail of the weight SSBO contains SDEF records. PMX meshes
    // without SDEF keep the existing buffer size and linear path.
    uint sdef = uint(VertexCount) * 4u + vid * 10u;
    if (sdef + 9u < uint(boneWeights.length()) && boneWeights[sdef] > 0.5
            && bi.x >= 0 && bi.y >= 0 && bi.x < MaxBones && bi.y < MaxBones) {
        mat4 m0 = boneMatrices[bi.x], m1 = boneMatrices[bi.y];
        vec3 c = weightVector(sdef + 1u), r0 = weightVector(sdef + 4u), r1 = weightVector(sdef + 7u);
        vec3 radius = r0 * bw.x + r1 * bw.y;
        vec4 rotation = blendBoneRotation(boneQuaternion(m0), boneQuaternion(m1), bw.y);
        vec3 center = (m0 * vec4(c + (r0 - radius) * 0.5, 1.0)).xyz * bw.x
                    + (m1 * vec4(c + (r1 - radius) * 0.5, 1.0)).xyz * bw.y;
        skinnedPos.xyz = center + rotateBoneVector(rotation, pos - c);
        skinnedNor = normalize(rotateBoneVector(rotation, nor));
    }

    // 轻量级 GPU 防穿模（Pass 1: 身体代理胶囊 c1.w >= -0.5；Pass 2: 可行走方块顶面 C1 软地板 c1.w < -0.5）
    if (ColliderCount > 0) {
        uint packedMask = vertexColliderMasks[vid];
        if (packedMask != 0u) {
            uint maskBits = packedMask & 0xFFFFu;
            float pushWeight = float((packedMask >> 16u) & 0xFFu) * (1.0 / 255.0);
            float restAllowance = float((packedMask >> 24u) & 0xFFu) * 0.015;
            vec3 p = skinnedPos.xyz;
            int count = min(ColliderCount, 80);

            if (maskBits != 0u) {
                vec3 totalPush = vec3(0.0);
                for (int c = 0; c < count; c++) {
                    vec4 c1 = colliderData[c * 2 + 1];
                    if (c1.w < -0.5) continue;
                    uint groupBit = 1u << uint(clamp(int(c1.w + 0.5), 0, 15));
                    if ((maskBits & groupBit) == 0u) continue;
                    vec4 c0 = colliderData[c * 2];
                    vec3 a = c0.xyz;
                    vec3 b = c1.xyz;
                    float r = c0.w;
                    float effRadius = r - restAllowance + (restAllowance <= 0.001 ? 0.015 : 0.0);
                    if (effRadius <= 0.001) continue;
                    vec3 ab = b - a;
                    float abLenSq = dot(ab, ab);
                    float t = abLenSq > 1e-6 ? clamp(dot(p - a, ab) / abLenSq, 0.0, 1.0) : 0.0;
                    vec3 closest = a + ab * t;
                    vec3 delta = p - closest;
                    float dist = length(delta);
                    if (dist < effRadius) {
                        vec3 dir = dist > 1e-4 ? (delta / dist) : (length(skinnedNor) > 1e-4 ? skinnedNor : vec3(0.0, 0.0, 1.0));
                        totalPush += dir * (effRadius - dist);
                    }
                }
                float pushLen = length(totalPush);
                if (pushLen > 1e-5) {
                    float clampedLen = 1.1 * tanh(pushLen / 1.1) * pushWeight;
                    p += (totalPush / pushLen) * clampedLen;
                }
            }

            float groundWeight = smoothstep(0.05, 0.35, pushWeight);
            if (groundWeight > 0.001) {
                for (int c = 0; c < count; c++) {
                    vec4 c1 = colliderData[c * 2 + 1];
                    if (c1.w >= -0.5) continue;
                    vec4 c0 = colliderData[c * 2];
                    float pmxPerMeter = -c1.w;
                    float skinTop = 0.008 * pmxPerMeter;
                    float skinSide = 0.022 * pmxPerMeter;
                    float hx = c1.x + skinSide;
                    float hy = c1.y + skinTop;
                    float hz = c1.z + skinSide;

                    vec3 rel = p - c0.xyz;
                    float cy = cos(c0.w);
                    float sy = sin(c0.w);
                    float lx = rel.x * cy + rel.z * sy;
                    float lz = -rel.x * sy + rel.z * cy;
                    float ly = rel.y;

                    if (abs(lx) < hx && abs(ly) < hy && abs(lz) < hz) {
                        float penX = hx - abs(lx);
                        float penZ = hz - abs(lz);
                        float penTop = hy - ly;
                        float maxTop = 0.45 * pmxPerMeter;
                        float maxSide = 0.55 * pmxPerMeter;

                        vec3 localPush = vec3(0.0);
                        if (penTop <= penX && penTop <= penZ && penTop < maxTop) {
                            float cushionMax = 0.004 * pmxPerMeter;
                            float depth = max(0.0, penTop - cushionMax);
                            float cushion = cushionMax * (1.0 - exp(-depth / (0.04 * pmxPerMeter)));
                            localPush.y = max(0.0, penTop - cushion);
                        } else if (penX <= penZ && penX < maxSide) {
                            localPush.x = lx >= 0.0 ? penX : -penX;
                        } else if (penZ < maxSide) {
                            localPush.z = lz >= 0.0 ? penZ : -penZ;
                        }

                        if (dot(localPush, localPush) > 1e-10) {
                            float wx = localPush.x * cy - localPush.z * sy;
                            float wz = localPush.x * sy + localPush.z * cy;
                            p.x += wx * groundWeight;
                            p.y += localPush.y * groundWeight;
                            p.z += wz * groundWeight;
                        }
                    }
                }
            }

            skinnedPos.xyz = p;
        }
    }

    // 软组织双指捏捏 & Shift 单球按压形变场（纯空间坐标 C² 连续函数，杜绝接缝撕裂；保序深度窗防内层反穿）
    float pinchStrength = PinchCenterStrength.w;
    float pinchTwist = PinchParams.x;
    if (pinchStrength > 0.0001 || abs(pinchTwist) > 0.0001) {
        vec3 center = PinchCenterStrength.xyz;
        float rLim = PinchParams.w;
        vec3 rel = skinnedPos.xyz - center;
        if (dot(rel, rel) < rLim * rLim) {
            vec3 N = PinchNormalHalfGap.xyz;
            vec3 U = PinchAxisFingerRadius.xyz;
            vec3 V = cross(N, U);
            float vLen = length(V);
            if (vLen > 0.5) {
                V /= vLen;
                float cu = dot(rel, U);
                float cv = dot(rel, V);
                float cw = dot(rel, N);

                float indentDepth = PinchParams.y;
                float bulgeHeight = PinchParams.z;
                float outerD = max(rLim * 0.45, 0.08);
                float innerD = max(max(indentDepth * 3.8, rLim * 0.42), 0.12);
                float cwNorm = cw >= 0.0 ? (cw / outerD) : (cw / innerD);
                float depthWin = exp(-(cwNorm * cwNorm));
                if (depthWin > 0.0001) {
                    float halfGap = PinchNormalHalfGap.w;
                    float rf = max(PinchAxisFingerRadius.w, 0.0001);
                    float invRf2 = 1.0 / (rf * rf);
                    float rSq = cu * cu + cv * cv;

                    if (halfGap <= 0.0001) {
                        // 单球软组织按压（Shift + 左键触摸球）
                        float g = exp(-rSq * invRf2);
                        float r = sqrt(rSq);
                        float ringN = (r - rf * 1.25) / (rf * 0.55);
                        float ring = exp(-(ringN * ringN));
                        float dh = (-indentDepth * g + bulgeHeight * ring) * pinchStrength * depthWin;
                        skinnedPos.xyz += N * dh;

                        float gradBoost = 1.45;
                        float gradU = gradBoost * indentDepth * pinchStrength * depthWin * 2.0 * invRf2 * cu * g;
                        float gradV = gradBoost * indentDepth * pinchStrength * depthWin * 2.0 * invRf2 * cv * g;
                        if (r > 1e-5) {
                            float ringSlope = -gradBoost * bulgeHeight * pinchStrength * depthWin * ring * 2.0 * ringN / (rf * 0.55);
                            gradU += ringSlope * (cu / r);
                            gradV += ringSlope * (cv / r);
                        }
                        float gradLen = sqrt(gradU * gradU + gradV * gradV);
                        if (gradLen > 0.72) {
                            float s = 0.72 / gradLen;
                            gradU *= s;
                            gradV *= s;
                        }
                        vec3 candNor = skinnedNor - U * gradU - V * gradV;
                        if (dot(candNor, candNor) > 1e-8) {
                            skinnedNor = normalize(candNor);
                        }
                    } else {
                        // 双指捏捏与扭转（Alt + 左键）
                        float du1 = cu - halfGap;
                        float du2 = cu + halfGap;
                        float g1 = exp(-(du1 * du1 + cv * cv) * invRf2);
                        float g2 = exp(-(du2 * du2 + cv * cv) * invRf2);

                        float indent = -indentDepth * pinchStrength * (g1 + g2) * depthWin;

                        float bandU = max(halfGap * 1.15, rf);
                        float bandV = rf * 1.25;
                        float bU = cu / bandU;
                        float bV = cv / bandV;
                        float between = exp(-(bU * bU + bV * bV));
                        float shiftU = -cu * (0.28 * pinchStrength) * between * depthWin;

                        float midU = max(halfGap * 0.55, rf * 0.55);
                        float midV = rf * 0.9;
                        float mU = cu / midU;
                        float mV = cv / midV;
                        float centerG = exp(-(mU * mU + mV * mV));
                        float bulge = bulgeHeight * pinchStrength * centerG * depthWin
                                * (1.0 - 0.65 * clamp(g1 + g2, 0.0, 1.0));

                        float dh = indent + bulge;
                        float newU = cu + shiftU;
                        float newV = cv;

                        float twistSigma2 = max(rLim * rLim * 0.36, 0.00001);
                        float twistW = exp(-rSq / twistSigma2) * depthWin;
                        float ang = pinchTwist * twistW;
                        float sa = sin(ang);
                        float ca = cos(ang);
                        float rotU = newU * ca - newV * sa;
                        float rotV = newU * sa + newV * ca;

                        skinnedPos.xyz = center + U * rotU + V * rotV + N * (cw + dh);

                        float gradBoost = 1.45;
                        float gradScale = gradBoost * indentDepth * pinchStrength * depthWin * 2.0 * invRf2;
                        float gradU = gradScale * (du1 * g1 + du2 * g2);
                        float gradV = gradScale * cv * (g1 + g2);
                        float bulgeScale = gradBoost * bulgeHeight * pinchStrength * depthWin * centerG * 2.0;
                        gradU -= bulgeScale * cu / (midU * midU);
                        gradV -= bulgeScale * cv / (midV * midV);
                        float gradLen = sqrt(gradU * gradU + gradV * gradV);
                        if (gradLen > 0.72) {
                            float s = 0.72 / gradLen;
                            gradU *= s;
                            gradV *= s;
                        }

                        float nu = dot(skinnedNor, U) - gradU;
                        float nv = dot(skinnedNor, V) - gradV;
                        float nw = dot(skinnedNor, N);
                        float rnu = nu * ca - nv * sa;
                        float rnv = nu * sa + nv * ca;
                        vec3 candNor = U * rnu + V * rnv + N * nw;
                        if (dot(candNor, candNor) > 1e-8) {
                            skinnedNor = normalize(candNor);
                        }
                    }
                }
            }
        }
    }

    // 写入位置/法线输出
    skinnedPositions[base3] = skinnedPos.x;
    skinnedPositions[base3 + 1] = skinnedPos.y;
    skinnedPositions[base3 + 2] = skinnedPos.z;

    skinnedNormals[base3] = skinnedNor.x;
    skinnedNormals[base3 + 1] = skinnedNor.y;
    skinnedNormals[base3 + 2] = skinnedNor.z;

    // 应用 UV Morph 偏移并写入输出（UvMorphCount < 0 表示无 UV 处理）
    if (UvMorphCount >= 0) {
        float u = origUVs[base2];
        float v = origUVs[base2 + 1];
        if (UvMorphCount > 0) {
            uint start = uvMorphOffsets[vid];
            uint end = uvMorphOffsets[vid + 1u];
            uint dataBase = uint(VertexCount) + 1u;
            for (uint e = start; e < end; e++) {
                uint entryIdx = dataBase + e * 3u;
                uint m = uvMorphOffsets[entryIdx];
                if (m < uint(UvMorphCount)) {
                    float w = uvMorphWeights[m];
                    if (abs(w) > 0.001) {
                        u += uintBitsToFloat(uvMorphOffsets[entryIdx + 1u]) * w;
                        v += uintBitsToFloat(uvMorphOffsets[entryIdx + 2u]) * w;
                    }
                }
            }
        }
        skinnedUVs[base2] = u;
        skinnedUVs[base2 + 1] = v;
    }
}
