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
static std::mutex gAppLifetimeMutex;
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
static void roundedBox(ANativeWindow_Buffer&b,int x,int y,int w,int h,int r,uint32_t color){
 if(w<=0||h<=0)return;
 box(b,x+r,y,w-2*r,h,color);box(b,x,y+r,r,h-2*r,color);box(b,x+w-r,y+r,r,h-2*r,color);
 disk(b,x+r,y+r,r,color);disk(b,x+w-r-1,y+r,r,color);disk(b,x+r,y+h-r-1,r,color);disk(b,x+w-r-1,y+h-r-1,r,color);
}
static void drawTextClipped(ANativeWindow_Buffer&b,int x,int y,const std::string&s,int scale,uint32_t color,int maxWidth){
 std::string shown=s;int maxChars=std::max(0,maxWidth/(scale*6));
 if((int)shown.size()>maxChars){if(maxChars>3)shown=shown.substr(0,(size_t)maxChars-3)+"...";else shown=shown.substr(0,(size_t)maxChars);}
 drawText(b,x,y,shown,scale,color);
}
static void render(App&a){
 if(!a.native->window)return;
 ANativeWindow_Buffer b{};
 if(ANativeWindow_lock(a.native->window,&b,nullptr)!=0)return;
 // Every raster primitive writes 32-bit pixels; never touch a differently formatted buffer.
 if(b.format!=WINDOW_FORMAT_RGBA_8888){ANativeWindow_unlockAndPost(a.native->window);LOGE("Unsupported window pixel format: %d",b.format);return;}
 a.width=b.width;a.height=b.height;
 const int w=b.width,h=b.height;
 const int unit=std::clamp(std::min(w,h)/360,3,6);
 const uint32_t bg=rgba(8,7,18),panel=rgba(24,18,42),panel2=rgba(34,24,58);
 const uint32_t purple=rgba(177,111,255),pink=rgba(255,104,210),white=rgba(250,247,255),muted=rgba(166,154,190),green=rgba(100,245,190);
 box(b,0,0,w,h,bg);
 std::vector<uint8_t> frame;int iw=0,ih=0;std::vector<HandPose> hands;std::vector<Particle> trails;std::vector<Mode> modes;
 std::string status,title,sequence;int mode=0,score=0;bool recording=false,customReady=false;HandPose customPose;
 float targetX=.5f,targetY=.45f;
 {std::lock_guard<std::mutex>l(a.mutex);if(a.imageReady){frame=a.rgb;iw=a.imageW;ih=a.imageH;}hands=a.hands;trails=a.trails;modes=a.modes;status=a.status;title=a.title;sequence=a.sequence;mode=a.mode;score=a.score;recording=a.recording;customReady=a.customReady;customPose=a.customPose;targetX=a.targetX;targetY=a.targetY;}
 // Camera preview fills the main canvas; a dark tint keeps the interface legible.
 const int navH=unit*58,headerH=unit*45,contentTop=headerH+unit*7,contentBottom=h-navH-unit*8;
 if(!frame.empty()&&iw>0&&ih>0){
  for(int y=contentTop;y<contentBottom;y++){int sy=(y-contentTop)*ih/std::max(1,contentBottom-contentTop);for(int x=0;x<w;x++){int sx=x*iw/w;size_t p=((size_t)sy*iw+sx)*3;uint8_t rr=frame[p],gg=frame[p+1],bb=frame[p+2];pixel(b,x,y,rgba(rr,gg,bb));}}
 }else{
  for(int y=contentTop;y<contentBottom;y+=unit*5)box(b,0,y,w,unit,rgba(17,12,30));
 }
 // Soft scanner rings behind the hand.
 for(int ring=0;ring<4;ring++){
  int radius=unit*(34+ring*19);
  for(int deg=0;deg<360;deg+=3){float rad=deg*.0174532925f;int x=w/2+(int)(std::cos(rad)*radius),y=contentTop+(contentBottom-contentTop)/2+(int)(std::sin(rad)*radius);disk(b,x,y,std::max(1,unit/2),rgba(83,48,125));}
 }
 // Hand skeleton with a luminous joint treatment.
 for(const auto&hand:hands){
  const int edges[][2]={{0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},{5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},{13,17},{17,18},{18,19},{19,20},{0,17}};
  for(const auto&e:edges){const auto&p=hand.points[e[0]],&q=hand.points[e[1]];drawLine(b,(int)(p.x*w),(int)(contentTop+p.y*(contentBottom-contentTop)),(int)(q.x*w),(int)(contentTop+q.y*(contentBottom-contentTop)),purple);}
  for(const auto&p:hand.points){int x=(int)(p.x*w),y=(int)(contentTop+p.y*(contentBottom-contentTop));disk(b,x,y,unit*4,rgba(139,76,220));disk(b,x,y,unit*2,white);}
 }
 // Header
 roundedBox(b,unit*5,unit*5,w-unit*10,unit*34,unit*8,rgba(22,16,38));
 disk(b,unit*18,unit*22,unit*5,purple);
 drawText(b,unit*30,unit*14,"MAGIC SIGNS",unit,white);
 drawTextClipped(b,w-unit*150,unit*16,"LIVE HAND TRACKING",unit,muted,unit*135);
 roundedBox(b,w-unit*67,unit*8,unit*59,unit*25,unit*6,rgba(104,58,166));
 drawText(b,w-unit*60,unit*17,"FLIP",unit,white);
 // Status pill
 roundedBox(b,unit*9,contentTop+unit*8,w-unit*18,unit*23,unit*7,rgba(19,14,34,225));
 disk(b,unit*21,contentTop+unit*19,unit*3,hands.empty()?pink:green);
 drawTextClipped(b,unit*31,contentTop+unit*14,hands.empty()?"SHOW YOUR HAND TO THE CAMERA":"HAND DETECTED",unit,white,w-unit*48);
 // Gesture result card
 const int cardY=contentBottom-unit*91,cardH=unit*78;
 roundedBox(b,unit*8,cardY,w-unit*16,cardH,unit*9,rgba(18,13,32,238));
 drawText(b,unit*17,cardY+unit*10,"DETECTED SIGN",unit,muted);
 std::string gesture=hands.empty()?"NO HANDS":hands[0].label;
 if(hands.size()>1)gesture+=" + "+hands[1].label;
 if(mode==5&&customReady&&!hands.empty()&&handSimilarity(customPose,hands[0])>.91f)gesture="CUSTOM MATCH";
 const int gestureScale=std::clamp(unit+1,2,6);
 drawTextClipped(b,unit*17,cardY+unit*32,gesture,gestureScale,white,w-unit*34);
 drawTextClipped(b,unit*17,cardY+unit*59,hands.empty()?"PLACE ONE HAND IN VIEW":status,unit,muted,w-unit*34);
 if(mode==0&&!sequence.empty())drawTextClipped(b,unit*15,cardY-unit*19,sequence,unit,pink,w-unit*30);
 if(mode==1){disk(b,(int)(targetX*w),(int)(contentTop+targetY*(contentBottom-contentTop)),unit*8,pink);drawText(b,unit*14,cardY-unit*18,"SCORE "+std::to_string(score),unit,white);}
 if(mode==4)for(const auto&p:trails)disk(b,(int)(p.x*w),(int)(contentTop+p.y*(contentBottom-contentTop)),std::max(1,(int)(unit*5*p.life)),pink);
 if(mode==5){int by=contentTop+unit*38;roundedBox(b,(int)(w*.68f),by,(int)(w*.28f),unit*24,unit*6,rgba(102,48,164));drawText(b,(int)(w*.70f),by+unit*9,recording?"HOLD POSE":"RECORD",unit,white);}
 // Bottom mode dock
 roundedBox(b,unit*5,h-navH,w-unit*10,navH-unit*3,unit*9,rgba(20,15,34));
 const char* labels[]={"SIGNS","GAME","SWIPE","STUDIO","MAGIC","CUSTOM"};
 int gap=unit*2,margin=unit*8,bw=(w-margin*2-gap*2)/3,bh=(navH-unit*13)/2;
 for(int i=0;i<6;i++){
  int col=i%3,row=i/3,x=margin+col*(bw+gap),y=h-navH+unit*4+row*(bh+unit*3);
  roundedBox(b,x,y,bw,bh,unit*6,i==mode?rgba(104,58,166):rgba(39,29,57));
  drawTextClipped(b,x+unit*4,y+bh/2-unit*3,labels[i],unit,i==mode?white:muted,bw-unit*8);
 }
 ANativeWindow_unlockAndPost(a.native->window);
}
static void onCommand(android_app*n,int32_t cmd){auto*a=(App*)n->userData;if(!a)return;if(cmd==APP_CMD_INIT_WINDOW&&n->window){int rc=ANativeWindow_setBuffersGeometry(n->window,0,0,WINDOW_FORMAT_RGBA_8888);a->windowReady=(rc==0);if(rc!=0)LOGE("Unable to set RGBA8888 window buffer: %d",rc);}else if(cmd==APP_CMD_TERM_WINDOW)a->windowReady=false;}
static int onInput(android_app*n,AInputEvent*e){auto*a=(App*)n->userData;if(AInputEvent_getType(e)!=AINPUT_EVENT_TYPE_MOTION)return 0;if((AMotionEvent_getAction(e)&AMOTION_EVENT_ACTION_MASK)!=AMOTION_EVENT_ACTION_DOWN)return 1;
 float x=AMotionEvent_getX(e,0)/std::max(1,a->width),y=AMotionEvent_getY(e,0)/std::max(1,a->height);
 if(y<.12f&&x>.78f){
  JavaVM* vm=n->activity->vm;JNIEnv* env=nullptr;bool attached=false;
  if(vm&&vm->GetEnv((void**)&env,JNI_VERSION_1_6)!=JNI_OK){if(vm->AttachCurrentThread(&env,nullptr)==JNI_OK)attached=true;}
  if(env){jclass cls=env->GetObjectClass(n->activity->clazz);jmethodID method=cls?env->GetMethodID(cls,"flipCameraFromNative","()V"):nullptr;if(method)env->CallVoidMethod(n->activity->clazz,method);if(cls)env->DeleteLocalRef(cls);if(env->ExceptionCheck())env->ExceptionClear();}
  if(attached)vm->DetachCurrentThread();
  return 1;
 }
 std::lock_guard<std::mutex> lock(a->mutex);if(y>.82f&&a->modes.size()==6){float margin=.025f,gap=.012f,bw=(1-2*margin-2*gap)/3;int col=std::clamp((int)((x-margin)/(bw+gap)),0,2),row=std::clamp((int)((y-.82f)/.075f),0,1);a->mode=row*3+col;a->status=a->modes[a->mode].description;}else if(a->mode==5&&y>.085f&&y<.13f&&x>.7f){a->recording=true;a->status="HOLD YOUR POSE";}return 1;}
extern "C" JNIEXPORT void JNICALL
Java_com_trg_handtracking_TrackingActivity_nativeOnFrame(JNIEnv* env,jclass,jintArray pixels,jint width,jint height){
 std::lock_guard<std::mutex> lifetime(gAppLifetimeMutex);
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
 std::lock_guard<std::mutex> lifetime(gAppLifetimeMutex);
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
 {std::lock_guard<std::mutex> lifetime(gAppLifetimeMutex);gApp.store(&a);}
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
  if(a.windowReady) render(a);
  usleep(33000);
 }
 // Wait for any in-flight JNI callback before the stack-owned App is destroyed.
 {std::lock_guard<std::mutex> lifetime(gAppLifetimeMutex);gApp.store(nullptr);}
 n->userData=nullptr;
}
