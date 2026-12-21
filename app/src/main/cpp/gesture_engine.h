#pragma once
#include <array>
#include <string>
struct HandPoint { float x=0,y=0,z=0; };
struct HandPose { std::array<HandPoint,21> points{}; std::string label,handedness; };
std::string classifyHand(const HandPose& hand);
float handSimilarity(const HandPose& a,const HandPose& b);
