#include "gesture_engine.h"
#include <algorithm>
#include <cmath>

namespace {
float dist(const HandPoint& a, const HandPoint& b) {
    const float x=a.x-b.x, y=a.y-b.y, z=(a.z-b.z)*0.45f;
    return std::sqrt(x*x+y*y+z*z);
}

float angle(const HandPoint& a, const HandPoint& b, const HandPoint& c) {
    const float ux=a.x-b.x, uy=a.y-b.y, uz=a.z-b.z;
    const float vx=c.x-b.x, vy=c.y-b.y, vz=c.z-b.z;
    const float dot=ux*vx+uy*vy+uz*vz;
    const float lengths=std::sqrt(ux*ux+uy*uy+uz*uz)*std::sqrt(vx*vx+vy*vy+vz*vz);
    if(lengths<1.0e-5f) return 0.0f;
    return std::acos(std::clamp(dot/lengths,-1.0f,1.0f))*57.29578f;
}

// MediaPipe indices: MCP, PIP, DIP, tip. Check both finger joints;
// testing only the DIP makes curled fingers look extended.
bool fingerExtended(const HandPose& h, int mcp, int pip, int dip, int tip) {
    const float wristToTip=dist(h.points[tip],h.points[0]);
    const float wristToPip=dist(h.points[pip],h.points[0]);
    const float wristToMcp=dist(h.points[mcp],h.points[0]);
    return angle(h.points[mcp],h.points[pip],h.points[dip])>148.0f &&
           angle(h.points[pip],h.points[dip],h.points[tip])>145.0f &&
           wristToTip>wristToPip*1.10f &&
           wristToTip>wristToMcp*1.30f;
}
}

std::string classifyHand(const HandPose& h) {
    const bool index=fingerExtended(h,5,6,7,8);
    const bool middle=fingerExtended(h,9,10,11,12);
    const bool ring=fingerExtended(h,13,14,15,16);
    const bool little=fingerExtended(h,17,18,19,20);

    const float palmWidth=std::max(0.035f,dist(h.points[5],h.points[17]));
    const float thumbTipToIndexBase=dist(h.points[4],h.points[5]);
    const float thumbTipToWrist=dist(h.points[4],h.points[0]);
    const float thumbJointToWrist=dist(h.points[3],h.points[0]);
    const bool thumbJointsExtended=angle(h.points[1],h.points[2],h.points[3])>132.0f &&
                                   angle(h.points[2],h.points[3],h.points[4])>138.0f;
    const bool thumbOpen=thumbJointsExtended &&
                         thumbTipToIndexBase>palmWidth*0.78f &&
                         thumbTipToWrist>thumbJointToWrist*1.06f;
    const bool thumbTouchesIndex=dist(h.points[4],h.points[8])<palmWidth*0.42f;

    // Recognise the most specific poses before broad shapes.
    if(thumbTouchesIndex && middle && ring && little) return "OK";
    if(index && middle && ring && little) return "OPEN PALM";
    if(index && middle && !ring && !little) return "VICTORY";
    if(index && !middle && !ring && !little) return "POINT";
    if(index && middle && ring && !little) return "THREE";
    if(index && !middle && !ring && little) return "ROCK";
    if(thumbOpen && !index && !middle && !ring && !little)
        return h.points[4].y<h.points[2].y ? "THUMBS UP" : "THUMBS DOWN";
    if(!index && !middle && !ring && !little && !thumbOpen) return "FIST";
    if(thumbOpen && index && !middle && !ring && !little) return "L";
    return "UNKNOWN";
}

float handSimilarity(const HandPose& a,const HandPose& b) {
    const float scaleA=std::max(0.05f,dist(a.points[0],a.points[9]));
    const float scaleB=std::max(0.05f,dist(b.points[0],b.points[9]));
    float sum=0.0f;
    for(size_t i=0;i<21;i++) {
        const float dx=(a.points[i].x-a.points[0].x)/scaleA-(b.points[i].x-b.points[0].x)/scaleB;
        const float dy=(a.points[i].y-a.points[0].y)/scaleA-(b.points[i].y-b.points[0].y)/scaleB;
        sum+=std::sqrt(dx*dx+dy*dy);
    }
    return std::exp(-sum/21.0f);
}
