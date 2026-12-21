#include "gesture_engine.h"
#include <algorithm>
#include <cmath>
namespace {
float dist(const HandPoint&a,const HandPoint&b){float x=a.x-b.x,y=a.y-b.y,z=(a.z-b.z)*.45f;return std::sqrt(x*x+y*y+z*z);}
float angle(const HandPoint&a,const HandPoint&b,const HandPoint&c){
 float ux=a.x-b.x,uy=a.y-b.y,uz=a.z-b.z,vx=c.x-b.x,vy=c.y-b.y,vz=c.z-b.z;
 float d=ux*vx+uy*vy+uz*vz,n=std::sqrt(ux*ux+uy*uy+uz*uz)*std::sqrt(vx*vx+vy*vy+vz*vz);
 return n<1e-5f?0:std::acos(std::clamp(d/n,-1.f,1.f))*57.29578f;
}
bool up(const HandPose&h,int m,int p,int d,int t){return angle(h.points[p],h.points[d],h.points[t])>145.f&&dist(h.points[t],h.points[0])>dist(h.points[p],h.points[0])*1.08f&&dist(h.points[t],h.points[0])>dist(h.points[m],h.points[0])*1.2f;}
}
std::string classifyHand(const HandPose&h){
 bool i=up(h,5,6,7,8),m=up(h,9,10,11,12),r=up(h,13,14,15,16),l=up(h,17,18,19,20);
 float palm=std::max(.06f,dist(h.points[5],h.points[17]));
 bool thumb=dist(h.points[4],h.points[5])>palm*.9f;
 if(dist(h.points[4],h.points[8])<palm*.42f&&m&&r&&l)return "OK";
 if(i&&m&&r&&l)return "OPEN PALM";
 if(!i&&!m&&!r&&!l&&!thumb)return "FIST";
 if(i&&m&&!r&&!l)return "VICTORY";
 if(i&&!m&&!r&&!l)return "POINT";
 if(i&&!m&&!r&&l)return "ROCK";
 if(i&&m&&r&&!l)return "THREE";
 if(thumb&&!i&&!m&&!r&&!l)return h.points[4].y<h.points[2].y?"THUMBS UP":"THUMBS DOWN";
 return "UNKNOWN";
}
float handSimilarity(const HandPose&a,const HandPose&b){
 float sa=std::max(.05f,dist(a.points[0],a.points[9])),sb=std::max(.05f,dist(b.points[0],b.points[9])),sum=0;
 for(size_t i=0;i<21;i++){float dx=(a.points[i].x-a.points[0].x)/sa-(b.points[i].x-b.points[0].x)/sb;float dy=(a.points[i].y-a.points[0].y)/sa-(b.points[i].y-b.points[0].y)/sb;sum+=std::sqrt(dx*dx+dy*dy);}
 return std::exp(-sum/21.f);
}
