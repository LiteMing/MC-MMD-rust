#version 430 core
layout(local_size_x=128) in;
layout(std430,binding=0) readonly buffer Targets { vec4 target[]; };
layout(std430,binding=1) readonly buffer Source { vec4 src[]; };
layout(std430,binding=2) buffer Destination { vec4 dst[]; };
layout(std430,binding=3) readonly buffer Boxes { vec4 boxes[]; };
layout(std430,binding=4) readonly buffer Slots { uint slots[]; };
layout(std430,binding=5) readonly buffer TriangleOffsets { uint offsets[]; };
layout(std430,binding=6) readonly buffer Triangles { uint tri[]; };
layout(std430,binding=7) readonly buffer Links { uint links[]; };
layout(std430,binding=8) readonly buffer Entries { uvec4 entries[]; };
layout(std430,binding=9) readonly buffer Params { vec4 params[]; };
layout(location=0) uniform int Stage;
layout(location=1) uniform int Count;
layout(location=2) uniform uvec2 Members;
layout(location=3) uniform uvec2 Floors;
layout(location=4) uniform vec3 Center;
layout(location=5) uniform vec4 Escape;
layout(location=6) uniform vec4 WorldToModel;
layout(location=7) uniform float PmxPerMeter;
layout(location=8) uniform mat4 ModelToGrid;
layout(location=12) uniform float Influence;

vec3 rotate(vec4 q,vec3 p) {
    vec3 c=2.0*cross(q.xyz,p);
    return p+q.w*c+cross(q.xyz,c);
}
vec3 grid(vec3 model) { return 4.0*(ModelToGrid*vec4(model,1)).xyz; }
vec3 ray(vec3 p) {
    vec3 t=p-Center;
    t-=Escape.xyz*dot(t,Escape.xyz);
    return Escape.xyz + t*(Escape.w/max(.35,length(t)));
}
// Each of these planes supports the entire convex primitive. Limit their slope
// so moving farther along any particle's ray preserves all earlier inequalities.
shared vec4 planes[64*7];
vec4 planeFor(uint i,vec3 normal) {
    vec4 q=boxes[3u*i+2u];
    vec3 local=rotate(vec4(-q.xyz,q.w),normal);
    return vec4(normal,dot(normal,boxes[3u*i].xyz)+dot(abs(local),boxes[3u*i+1u].xyz)+.025*length(normal));
}
void preparePlanes() {
    uint lane=gl_LocalInvocationIndex;
    for(uint k=lane;k<448u;k+=128u) {
        uint i=k/7u, f=k%7u;
        if((Members[i>>5u]&(1u<<(i&31u)))==0u) continue;
        vec3 plane=Escape.xyz;
        if(f<6u) {
            vec3 unit=vec3(0);
            unit[f/2u]=(f%2u==0u)?1.0:-1.0;
            vec3 face=rotate(boxes[3u*i+2u],unit);
            float forward=dot(face,Escape.xyz);
            vec3 tangent=face-Escape.xyz*forward;
            plane+=tangent/max(1e-5,max(forward,length(tangent)));
        }
        planes[k]=planeFor(i,plane);
    }
    barrier();
}
float travel(vec4 plane,vec3 p,vec3 direction) {
    return (plane.w-dot(plane.xyz,p))/dot(plane.xyz,direction);
}
float clearance(uint box,vec3 p,vec3 direction) {
    float d=1e20;
    for(uint k=0u;k<7u;k++) d=min(d,travel(planes[box*7u+k],p,direction));
    return d;
}
void main() {
    if(Stage==1) preparePlanes();
    uint i=gl_GlobalInvocationID.x;
    if(i>=uint(Count)) return;
    vec3 p=src[i].xyz;
    if(Stage==0) {
        vec3 raw=grid(target[i].xyz);
        vec3 solved=grid(p);
        float dist=1e10;
        for(int part=0;part<2;part++) {
            uint bits=Members[part];
            while(bits!=0u) {
                uint b=uint(part*32+findLSB(bits))*3u;
                bits&=bits-1u;
                vec4 q=boxes[b+2u];
                vec3 rel=rotate(vec4(-q.xyz,q.w),raw-boxes[b].xyz);
                dist=min(dist,length(max(abs(rel)-boxes[b+1u].xyz,vec3(0))));
            }
        }
        float nearObstacle = 1.0 - smoothstep(.20, .55, dist);
        p = mix(solved, raw, nearObstacle * max(Influence, nearObstacle));
        for(int part=0;part<2;part++) {
            uint bits=Floors[part];
            while(bits!=0u) {
                uint b=uint(part*32+findLSB(bits))*3u;
                bits&=bits-1u;
                vec4 q=boxes[b+2u];
                vec3 rel=rotate(vec4(-q.xyz,q.w),p-boxes[b].xyz);
                vec3 h=boxes[b+1u].xyz;
                float rim=max(max(abs(rel.x)-h.x,abs(rel.z)-h.z),0.0);
                p.y+=max(0.0,h.y+.022-rel.y-rim);
            }
        }
        dst[i]=vec4(p,0);
        return;
    }
    if(Stage==1) {
        vec3 dir=ray(p);
        float relief=0.0;
        uint slot=slots[i];
        for(int part=0;part<2;part++) {
            uint bits=Members[part];
            while(bits!=0u) {
                uint b=uint(part*32+findLSB(bits));
                bits&=bits-1u;
                relief=max(relief,clearance(b,p,dir));
                if(slot==0xffffffffu) continue;
                for(uint t=offsets[slot];t<offsets[slot+1u];t++) {
                    vec3 a=src[tri[3u*t]].xyz, v=src[tri[3u*t+1u]].xyz, c=src[tri[3u*t+2u]].xyz;
                    vec3 da=ray(a),dv=ray(v),dc=ray(c);
                    float best=1e20, own=0.0;
                    for(uint k=0u;k<7u;k++) {
                        vec4 plane=planes[b*7u+k];
                        float worst=max(travel(plane,a,da),max(travel(plane,v,dv),travel(plane,c,dc)));
                        if(worst<best) {best=worst;own=travel(plane,p,dir);}
                        if(worst<=0.0) break;
                    }
                    relief=max(relief,own);
                }
            }
        }
        dst[i]=vec4(p,relief + params[i].w*smoothstep(0.0,.02,relief));
        return;
    }
    if(Stage==2) {
        // Share a large correction with the one-ring before it stretches a
        // short edge. Increasing clearance cannot reintroduce intersections.
        float relief=src[i].w;
        for(uint j=links[i];j<links[i+1u];j++) {
            uvec4 e=entries[j];
            if (e.w == 0u) {
                float edgeLength = length(target[i].xyz - target[e.x].xyz) / PmxPerMeter;
                relief = max(relief, src[e.x].w - .24 * edgeLength);
            }
        }
        dst[i]=vec4(p,relief);
        return;
    }
    vec3 finalGrid=p+ray(p)*src[i].w;
    // Stage 3 revisits the original solved buffer. Only this invocation owns dst[i].
    vec4 previous = dst[i];
    vec3 shift = rotate(WorldToModel, finalGrid - grid(previous.xyz)) * PmxPerMeter;
    float supportContact = smoothstep(.001, .015, length(shift) / PmxPerMeter);
    dst[i] = vec4(previous.xyz + shift, max(previous.w, supportContact));
}
