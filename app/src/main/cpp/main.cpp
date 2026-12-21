#include <android_native_app_glue.h>
#include <android/log.h>
#include <android/asset_manager.h>
#include <android/native_window.h>
#include <jni.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cctype>
#include <cstdlib>
#include <cstdint>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>
#include <utility>
#include "gesture_engine.h"
#include "trgvm/TRG-VM.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR,"HandTracking",__VA_ARGS__)
struct Mode{std::string id,title,description;};
struct Particle{float x,y,life;};
struct App{
 android_app* native=nullptr;std::vector<Mode> modes;int mode=3,score=0;
 std::string status="LOADING TRG",title="HAND TRACKING",gesture="SHOW YOUR HANDS",sequence;
 std::vector<HandPose> hands;std::vector<Particle> trails;std::mutex mutex;
 std::vector<uint8_t> rgb;int imageW=0,imageH=0;bool imageReady=false,windowReady=false;
 bool recording=false,customReady=false,cameraStarted=false;HandPose customPose;
 std::string customPath;float targetX=.5f,targetY=.45f,lastWrist=-1;
 int64_t stableAt=0,lastSequenceAt=0,lastSwipeAt=0;std::string lastStable;uint32_t randomState=0x9E3779B9u;
 int width=0,height=0;
};
static std::atomic<App*> gApp{nullptr};
static void updateModes(App&,const std::vector<HandPose>&);
static int64_t nowMs(){return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();}
static void saveBytes(const std::string&p,const std::vector<uint8_t>&d){std::ofstream f(p,std::ios::binary);if(f)f.write((const char*)d.data(),d.size());}
static bool copyAsset(AAssetManager*m,const char*n,const std::string&p){AAsset*a=AAssetManager_open(m,n,AASSET_MODE_BUFFER);if(!a)return false;size_t z=(size_t)AAsset_getLength(a);std::vector<uint8_t>d(z);int q=AAsset_read(a,d.data(),z);AAsset_close(a);if(q<0||(size_t)q!=z)return false;saveBytes(p,d);return true;}
static std::mutex outMutex;static std::string trgOutput;
static void trgOut(const char*d,size_t n,void*){std::lock_guard<std::mutex>l(outMutex);trgOutput.append(d,n);}
static void loadTrg(App&a){
 std::string base=a.native->activity->internalDataPath,src=base+"/modes.trg",bc=base+"/modes.trgb";
 if(!copyAsset(a.native->activity->assetManager,"modes.trg",src)){a.status="MISSING MODES.TRG";return;}
 char err[1024]{};if(trgvm_compile_file(src.c_str(),bc.c_str(),err,sizeof(err))){a.status=std::string("TRG COMPILE ")+err;return;}
 {std::lock_guard<std::mutex>l(outMutex);trgOutput.clear();}trgvm_set_output_callback(trgOut,nullptr);char output[4096]{};
 if(trgvm_run_file(bc.c_str(),output,sizeof(output),err,sizeof(err))){a.status=std::string("TRG ERROR ")+err;return;}
 std::istringstream in(trgOutput);std::string line;
 while(std::getline(in,line)){if(line.rfind("APP|",0)==0){a.title=line.substr(4);continue;}if(line.rfind("MODE|",0)==0){
  std::stringstream ss(line);std::string p;std::vector<std::string>v;while(std::getline(ss,p,'|'))v.push_back(p);
  if(v.size()>=4)a.modes.push_back({v[1],v[2],v[3]});
 }}
 a.status=a.modes.size()==6?"TRG CONFIG LOADED":"INVALID TRG MODE CONFIG";
}
static bool loadCustom(App&a){
 std::ifstream f(a.customPath);if(!f)return false;HandPose p;
 for(auto&v:p.points){char comma1=0,comma2=0;if(!(f>>v.x>>comma1>>v.y>>comma2>>v.z)||comma1!=','||comma2!=',')return false;}
 p.label="CUSTOM";a.customPose=p;a.customReady=true;return true;
}
static void saveCustom(App&a,const HandPose&h){
 std::ofstream f(a.customPath,std::ios::trunc);if(!f){a.status="CUSTOM SAVE FAILED";return;}
 for(auto&p:h.points)f<<p.x<<','<<p.y<<','<<p.z<<'\n';
 a.customPose=h;a.customReady=true;a.recording=false;a.status="CUSTOM POSE SAVED";
}
static void nextTarget(App&a){a.randomState=a.randomState*1664525u+1013904223u;a.targetX=.12f+(a.randomState%7600)/10000.f;a.randomState=a.randomState*1664525u+1013904223u;a.targetY=.22f+(a.randomState%4200)/10000.f;}
static void updateModes(App&a,const std::vector<HandPose>&hands){
 std::lock_guard<std::mutex> stateLock(a.mutex);
 a.status=hands.empty()?"CAMERA ACTIVE":"TRACKING ACTIVE";
 int64_t now=nowMs();
 std::string pose;
 for(const auto&h:hands){if(!pose.empty())pose+="+";pose+=h.label;}
 if(pose.empty()){a.lastStable.clear();a.lastWrist=-1;}
 else{
  if(pose!=a.lastStable){a.lastStable=pose;a.stableAt=now;}
  if(now-a.stableAt>550&&now-a.lastSequenceAt>700&&pose.find("UNKNOWN")==std::string::npos){
   if(a.sequence.empty()||a.sequence.substr(a.sequence.find_last_of('>')==std::string::npos?0:a.sequence.find_last_of('>')+1)!=pose){
    if(!a.sequence.empty())a.sequence+=" > ";a.sequence+=pose;
    if(a.sequence.size()>90)a.sequence.erase(0,a.sequence.find('>')+2);
   }
   a.lastSequenceAt=now;
  }
  float x=hands[0].points[0].x;
  if(a.mode==2&&a.lastWrist>=0&&std::fabs(x-a.lastWrist)>.3f&&now-a.lastSwipeAt>900){a.mode=(a.mode+(x<a.lastWrist?1:5))%6;a.lastSwipeAt=now;}
  a.lastWrist=x;
 }
 if(a.mode==1&&!hands.empty()&&std::hypot(hands[0].points[8].x-a.targetX,hands[0].points[8].y-a.targetY)<.075f){a.score++;nextTarget(a);}
 if(a.mode==4){for(const auto&h:hands)a.trails.push_back({h.points[8].x,h.points[8].y,1});for(auto&p:a.trails)p.life-=.025f;a.trails.erase(std::remove_if(a.trails.begin(),a.trails.end(),[](auto&p){return p.life<=0;}),a.trails.end());if(a.trails.size()>100)a.trails.erase(a.trails.begin(),a.trails.begin()+a.trails.size()-100);}
 if(a.mode==5&&a.recording&&!hands.empty())saveCustom(a,hands[0]);
 if(a.mode==5&&a.customReady&&!hands.empty()&&handSimilarity(a.customPose,hands[0])>.91f)a.gesture="CUSTOM MATCH";
}
static uint32_t rgba(uint8_t r,uint8_t g,uint8_t b,uint8_t a=255){return (uint32_t)r|((uint32_t)g<<8)|((uint32_t)b<<16)|((uint32_t)a<<24);}
static void pixel(ANativeWindow_Buffer&b,int x,int y,uint32_t c){if(x<0||y<0||x>=b.width||y>=b.height)return;((uint32_t*)b.bits)[y*b.stride+x]=c;}
static void box(ANativeWindow_Buffer&b,int x,int y,int w,int h,uint32_t c){for(int yy=std::max(0,y);yy<std::min(b.height,y+h);yy++){uint32_t*row=(uint32_t*)b.bits+yy*b.stride;for(int xx=std::max(0,x);xx<std::min(b.width,x+w);xx++)row[xx]=c;}}
static void drawLine(ANativeWindow_Buffer&b,int x0,int y0,int x1,int y1,uint32_t c){
 int dx=std::abs(x1-x0),sx=x0<x1?1:-1,dy=-std::abs(y1-y0),sy=y0<y1?1:-1,err=dx+dy;
 for(;;){pixel(b,x0,y0,c);if(x0==x1&&y0==y1)break;int e=2*err;if(e>=dy){err+=dy;x0+=sx;}if(e<=dx){err+=dx;y0+=sy;}}
}
static void disk(ANativeWindow_Buffer&b,int cx,int cy,int r,uint32_t c){for(int y=-r;y<=r;y++)for(int x=-r;x<=r;x++)if(x*x+y*y<=r*r)pixel(b,cx+x,cy+y,c);}
static const uint8_t* glyph(char c){
 static const uint8_t f[36][5]={
 {126,17,17,17,126},{127,73,73,73,54},{62,65,65,65,34},{127,65,65,34,28},{127,73,73,73,65},{127,9,9,9,1},{62,65,73,73,122},{127,8,8,8,127},{0,65,127,65,0},{32,64,65,63,1},{127,8,20,34,65},{127,64,64,64,64},{127,2,12,2,127},{127,4,8,16,127},{62,65,65,65,62},{127,9,9,9,6},{62,65,81,33,94},{127,9,25,41,70},{70,73,73,73,49},{1,1,127,1,1},{63,64,64,64,63},{31,32,64,32,31},{63,64,56,64,63},{99,20,8,20,99},{7,8,112,8,7},{97,81,73,69,67},
 {62,81,73,69,62},{0,66,127,64,0},{98,81,73,73,70},{34,73,73,73,54},{24,20,18,127,16},{47,73,73,73,49},{62,73,73,73,50},{1,113,9,5,3},{54,73,73,73,54},{38,73,73,73,62}};
 c=(char)std::toupper((unsigned char)c);if(c>='A'&&c<='Z')return f[c-'A'];if(c>='0'&&c<='9')return f[26+c-'0'];return nullptr;
}
static void drawText(ANativeWindow_Buffer&b,int x,int y,const std::string&s,int scale,uint32_t c){
 int cur=x;for(char ch:s){if(ch==' '){cur+=scale*6;continue;}auto g=glyph(ch);if(g)for(int col=0;col<5;col++)for(int row=0;row<7;row++)if(g[col]&(1<<row))box(b,cur+col*scale,y+row*scale,scale,scale,c);cur+=scale*6;}
}
static void render(App&a){
 if(!a.native->window)return;ANativeWindow_Buffer b{};if(ANativeWindow_lock(a.native->window,&b,nullptr)!=0)return;
 box(b,0,0,b.width,b.height,rgba(13,13,22));
 std::vector<uint8_t> frame;int iw=0,ih=0;std::vector<HandPose> hands;std::vector<Particle> trails;std::vector<Mode> modes;std::string status,title,sequence;int mode=0,score=0;bool recording=false,customReady=false;HandPose customPose;float targetX=.5f,targetY=.45f;
 {std::lock_guard<std::mutex>l(a.mutex);if(a.imageReady){frame=a.rgb;iw=a.imageW;ih=a.imageH;}hands=a.hands;trails=a.trails;modes=a.modes;status=a.status;title=a.title;sequence=a.sequence;mode=a.mode;score=a.score;recording=a.recording;customReady=a.customReady;customPose=a.customPose;targetX=a.targetX;targetY=a.targetY;}
 if(!frame.empty()&&iw>0&&ih>0){for(int y=0;y<b.height;y++){int sy=y*ih/b.height;for(int x=0;x<b.width;x++){int sx=x*iw/b.width;size_t p=((size_t)sy*iw+sx)*3;pixel(b,x,y,rgba(frame[p],frame[p+1],frame[p+2]));}}}
 const uint32_t purple=rgba(184,143,255),white=rgba(255,255,255),dark=rgba(16,12,28,220);
 const int scale=std::max(1,b.width/650);
 for(auto&h:hands){const int e[][2]={{0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},{5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},{13,17},{17,18},{18,19},{19,20},{0,17}};
  for(auto&q:e){auto p=h.points[q[0]],v=h.points[q[1]];drawLine(b,(int)(p.x*b.width),(int)(p.y*b.height),(int)(v.x*b.width),(int)(v.y*b.height),purple);}
  for(auto&p:h.points)disk(b,(int)(p.x*b.width),(int)(p.y*b.height),std::max(2,scale*2),white);
 }
 box(b,0,0,b.width,scale*28,dark);drawText(b,scale*8,scale*9,title,scale,white);
 drawText(b,scale*8,scale*42,status,scale,white);
 std::string gesture=hands.empty()?"NO HANDS":hands[0].label;if(hands.size()>1)gesture+=" + "+hands[1].label;if(mode==5&&customReady&&!hands.empty()&&handSimilarity(customPose,hands[0])>.91f)gesture="CUSTOM MATCH";
 box(b,scale*6,scale*62,b.width-scale*12,scale*28,dark);drawText(b,scale*12,scale*72,gesture,scale,white);
 if(mode==0&&!sequence.empty())drawText(b,scale*12,scale*104,sequence,scale,purple);
 if(mode==1){disk(b,(int)(targetX*b.width),(int)(targetY*b.height),scale*9,rgba(255,80,120));drawText(b,scale*12,scale*104,"SCORE "+std::to_string(score),scale,white);}
 if(mode==4)for(auto&p:trails)disk(b,(int)(p.x*b.width),(int)(p.y*b.height),std::max(1,(int)(scale*4*p.life)),rgba(255,140,255));
 if(mode==5){int by=(int)(b.height*.085f);box(b,(int)(b.width*.70f),by,(int)(b.width*.27f),(int)(b.height*.045f),rgba(90,45,145));drawText(b,(int)(b.width*.72f),by+scale*8,recording?"HOLD POSE":"RECORD",scale,white);}
 const int margin=scale*7,gap=scale*4,bw=(b.width-margin*2-gap*2)/3,bh=scale*27;
 for(int i=0;i<6&&i<(int)modes.size();i++){int col=i%3,row=i/3,x=margin+col*(bw+gap),y=b.height-scale*66+row*(bh+gap);box(b,x,y,bw,bh,i==mode?rgba(105,65,175):rgba(38,35,52));drawText(b,x+scale*4,y+scale*9,modes[i].title,scale,white);}
 ANativeWindow_unlockAndPost(a.native->window);
}

static void onCommand(android_app*n,int32_t cmd){auto*a=(App*)n->userData;if(cmd==APP_CMD_INIT_WINDOW&&n->window){a->windowReady=true;ANativeWindow_setBuffersGeometry(n->window,0,0,WINDOW_FORMAT_RGBA_8888);}else if(cmd==APP_CMD_TERM_WINDOW)a->windowReady=false;}
static int onInput(android_app*n,AInputEvent*e){auto*a=(App*)n->userData;if(AInputEvent_getType(e)!=AINPUT_EVENT_TYPE_MOTION)return 0;if((AMotionEvent_getAction(e)&AMOTION_EVENT_ACTION_MASK)!=AMOTION_EVENT_ACTION_DOWN)return 1;
 float x=AMotionEvent_getX(e,0)/std::max(1,a->width),y=AMotionEvent_getY(e,0)/std::max(1,a->height);std::lock_guard<std::mutex> lock(a->mutex);if(y>.82f&&a->modes.size()==6){float margin=.025f,gap=.012f,bw=(1-2*margin-2*gap)/3;int col=std::clamp((int)((x-margin)/(bw+gap)),0,2),row=std::clamp((int)((y-.82f)/.075f),0,1);a->mode=row*3+col;a->status=a->modes[a->mode].description;}else if(a->mode==5&&y>.085f&&y<.13f&&x>.7f){a->recording=true;a->status="HOLD YOUR POSE";}return 1;}
extern "C" JNIEXPORT void JNICALL
Java_com_trg_handtracking_TrackingActivity_nativeOnFrame(JNIEnv* env,jclass,jintArray pixels,jint width,jint height){
 App* app=gApp.load();
 if(!app||!pixels||width<=0||height<=0)return;
 jsize length=env->GetArrayLength(pixels);
 if((int64_t)length<(int64_t)width*height)return;
 jint* values=env->GetIntArrayElements(pixels,nullptr);
 if(!values)return;
 std::vector<uint8_t> rgb((size_t)width*height*3);
 for(int64_t i=0;i<(int64_t)width*height;i++){
  uint32_t p=(uint32_t)values[i];
  rgb[(size_t)i*3]=(uint8_t)((p>>16)&255);
  rgb[(size_t)i*3+1]=(uint8_t)((p>>8)&255);
  rgb[(size_t)i*3+2]=(uint8_t)(p&255);
 }
 env->ReleaseIntArrayElements(pixels,values,JNI_ABORT);
 std::lock_guard<std::mutex> lock(app->mutex);
 app->rgb=std::move(rgb);
 app->imageW=width;
 app->imageH=height;
 app->imageReady=true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_trg_handtracking_TrackingActivity_nativeOnLandmarks(JNIEnv* env,jclass,jfloatArray coordinates,jint handCount){
 App* app=gApp.load();
 if(!app||!coordinates)return;
 int count=std::clamp((int)handCount,0,2);
 jsize length=env->GetArrayLength(coordinates);
 if(length<count*63)return;
 jfloat* values=env->GetFloatArrayElements(coordinates,nullptr);
 if(!values)return;
 std::vector<HandPose> detected;
 detected.reserve((size_t)count);
 for(int n=0;n<count;n++){
  HandPose h;
  for(int p=0;p<21;p++){
   size_t i=(size_t)n*63+(size_t)p*3;
   h.points[p]={values[i],values[i+1],values[i+2]};
  }
  h.label=classifyHand(h);
  detected.push_back(std::move(h));
 }
 env->ReleaseFloatArrayElements(coordinates,values,JNI_ABORT);
 {
  std::lock_guard<std::mutex> lock(app->mutex);
  app->hands=detected;
 }
 updateModes(*app,detected);
}

void android_main(android_app*n){
 App a;
 a.native=n;
 a.customPath=std::string(n->activity->internalDataPath)+"/custom_pose.csv";
 gApp.store(&a);
 loadTrg(a);
 loadCustom(a);
 nextTarget(a);
 n->userData=&a;
 n->onAppCmd=onCommand;
 n->onInputEvent=onInput;
 bool running=true;
 while(running){
  int events=0;
  android_poll_source*src=nullptr;
  while(ALooper_pollOnce(0,nullptr,&events,(void**)&src)>=0){
   if(src)src->process(n,src);
   if(n->destroyRequested){running=false;break;}
  }
  if(a.windowReady){
   ANativeWindow_Buffer b{};
   if(ANativeWindow_lock(n->window,&b,nullptr)==0){
    a.width=b.width;
    a.height=b.height;
    ANativeWindow_unlockAndPost(n->window);
   }
   render(a);
  }
  usleep(16000);
 }
 gApp.store(nullptr);
}
