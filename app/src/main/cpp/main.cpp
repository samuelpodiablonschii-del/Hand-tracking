#include <android_native_app_glue.h>
#include <android/log.h>
#include <android/asset_manager.h>
#include <android/native_window.h>
#include <camera/NdkCameraManager.h>
#include <camera/NdkCameraMetadata.h>
#include <media/NdkImageReader.h>
#include <jni.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cctype>
#include <cstdlib>
#include <fstream>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>
#include "gesture_engine.h"
#include "trgvm/TRG-VM.h"
#include "mediapipe/tasks/c/vision/hand_landmarker/hand_landmarker.h"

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
struct Camera{
 App* app=nullptr;ACameraManager* manager=nullptr;ACameraDevice* device=nullptr;
 ACameraCaptureSession* session=nullptr;AImageReader* reader=nullptr;ANativeWindow* readerWindow=nullptr;
 ACaptureSessionOutputContainer* outputs=nullptr;ACaptureSessionOutput* output=nullptr;
 ACameraOutputTarget* target=nullptr;ACaptureRequest* request=nullptr;
 MpHandLandmarkerPtr landmarker=nullptr;std::thread imageThread;std::atomic<bool> stop{false};
 int orientation=90;std::string modelPath;
};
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
 for(auto&v:p.points)if(!(f>>v.x)){return false;} // legacy files are comma-separated; parse below instead
 f.clear();f.seekg(0);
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
 int64_t now=nowMs();
 for(const auto&h:hands){if(h.label!=a.lastStable){a.lastStable=h.label;a.stableAt=now;}
  if(now-a.stableAt>550&&now-a.lastSequenceAt>700&&h.label!="UNKNOWN"){
   if(a.sequence.empty()||a.sequence.substr(a.sequence.find_last_of('>')==std::string::npos?0:a.sequence.find_last_of('>')+1)!=h.label){
    if(!a.sequence.empty())a.sequence+=" > ";a.sequence+=h.label;if(a.sequence.size()>90)a.sequence.erase(0,a.sequence.find('>')+2);
   }a.lastSequenceAt=now;
  }}
 if(!hands.empty()){
  float x=hands[0].points[0].x;
  if(a.mode==2&&a.lastWrist>=0&&std::fabs(x-a.lastWrist)>.3f&&now-a.lastSwipeAt>900){a.mode=(a.mode+(x<a.lastWrist?1:5))%6;a.lastSwipeAt=now;}
  a.lastWrist=x;
 }else a.lastWrist=-1;
 if(a.mode==1&&!hands.empty()&&std::hypot(hands[0].points[8].x-a.targetX,hands[0].points[8].y-a.targetY)<.075f){a.score++;nextTarget(a);}
 if(a.mode==4){for(auto&h:hands)a.trails.push_back({h.points[8].x,h.points[8].y,1});for(auto&p:a.trails)p.life-=.025f;a.trails.erase(std::remove_if(a.trails.begin(),a.trails.end(),[](auto&p){return p.life<=0;}),a.trails.end());if(a.trails.size()>100)a.trails.erase(a.trails.begin(),a.trails.begin()+a.trails.size()-100);}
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
 ANativeWindow_setBuffersGeometry(a.native->window,b.width,b.height,WINDOW_FORMAT_RGBA_8888);
 box(b,0,0,b.width,b.height,rgba(13,13,22));
 std::vector<uint8_t> frame;int iw=0,ih=0;std::vector<HandPose> hands;
 {std::lock_guard<std::mutex>l(a.mutex);if(a.imageReady){frame=a.rgb;iw=a.imageW;ih=a.imageH;}hands=a.hands;}
 if(!frame.empty()&&iw>0&&ih>0){for(int y=0;y<b.height;y++){int sy=y*ih/b.height;for(int x=0;x<b.width;x++){int sx=x*iw/b.width;size_t p=((size_t)sy*iw+sx)*3;pixel(b,x,y,rgba(frame[p],frame[p+1],frame[p+2]));}}}
 const uint32_t purple=rgba(184,143,255),white=rgba(255,255,255),dark=rgba(16,12,28,220);
 const int scale=std::max(1,b.width/650);
 for(auto&h:hands){const int e[][2]={{0,1},{1,2},{2,3},{3,4},{0,5},{5,6},{6,7},{7,8},{5,9},{9,10},{10,11},{11,12},{9,13},{13,14},{14,15},{15,16},{13,17},{17,18},{18,19},{19,20},{0,17}};
  for(auto&q:e){auto p=h.points[q[0]],v=h.points[q[1]];drawLine(b,(int)(p.x*b.width),(int)(p.y*b.height),(int)(v.x*b.width),(int)(v.y*b.height),purple);}
  for(auto&p:h.points)disk(b,(int)(p.x*b.width),(int)(p.y*b.height),std::max(2,scale*2),white);
 }
 box(b,0,0,b.width,scale*28,dark);drawText(b,scale*8,scale*9,a.title,scale,white);
 drawText(b,scale*8,scale*42,a.status,scale,white);
 a.gesture=hands.empty()?"NO HANDS":hands[0].label;if(hands.size()>1)a.gesture+=" + "+hands[1].label;
 box(b,scale*6,scale*62,b.width-scale*12,scale*28,dark);drawText(b,scale*12,scale*72,a.gesture,scale,white);
 if(a.mode==0&&!a.sequence.empty())drawText(b,scale*12,scale*104,a.sequence,scale,purple);
 if(a.mode==1){disk(b,(int)(a.targetX*b.width),(int)(a.targetY*b.height),scale*9,rgba(255,80,120));drawText(b,scale*12,scale*104,"SCORE "+std::to_string(a.score),scale,white);}
 if(a.mode==4)for(auto&p:a.trails)disk(b,(int)(p.x*b.width),(int)(p.y*b.height),std::max(1,(int)(scale*4*p.life)),rgba(255,140,255));
 if(a.mode==5){box(b,b.width-scale*170,scale*36,scale*160,scale*25,rgba(90,45,145));drawText(b,b.width-scale*160,scale*44,a.recording?"HOLD POSE":"RECORD",scale,white);}
 const int margin=scale*7,gap=scale*4,bw=(b.width-margin*2-gap*2)/3,bh=scale*27;
 for(int i=0;i<6&&i<(int)a.modes.size();i++){int col=i%3,row=i/3,x=margin+col*(bw+gap),y=b.height-scale*66+row*(bh+gap);box(b,x,y,bw,bh,i==a.mode?rgba(105,65,175):rgba(38,35,52));drawText(b,x+scale*4,y+scale*9,a.modes[i].title,scale,white);}
 ANativeWindow_unlockAndPost(a.native->window);
}

static bool createLandmarker(Camera&c){
 MpHandLandmarkerOptions o{};o.base_options.model_asset_path=c.modelPath.c_str();o.base_options.delegate=MP_DELEGATE_CPU;
 o.base_options.host_environment=MP_HOST_ENVIRONMENT_ANDROID;o.base_options.host_system=MP_HOST_SYSTEM_ANDROID;o.base_options.host_version="2";o.base_options.app_id="com.trg.handtracking";
 o.running_mode=MP_RUNNING_MODE_VIDEO;o.num_hands=2;o.min_hand_detection_confidence=.55f;o.min_hand_presence_confidence=.55f;o.min_tracking_confidence=.5f;
 char*err=nullptr;MpStatus s=MpHandLandmarkerCreate(&o,&c.landmarker,&err);if(s!=kMpOk){c.app->status=std::string("MODEL ERROR ")+(err?err:"");std::free(err);return false;}return true;
}
static std::vector<uint8_t> convertYuv(Camera&c,AImage*i,int&ow,int&oh){
 int w=0,h=0;AImage_getWidth(i,&w);AImage_getHeight(i,&h);
 uint8_t *yp=nullptr,*up=nullptr,*vp=nullptr;int ylen=0,ulen=0,vlen=0,yr=0,ur=0,vr=0,ys=1,us=1,vs=1;
 AImage_getPlaneData(i,0,&yp,&ylen);AImage_getPlaneData(i,1,&up,&ulen);AImage_getPlaneData(i,2,&vp,&vlen);
 AImage_getPlaneRowStride(i,0,&yr);AImage_getPlaneRowStride(i,1,&ur);AImage_getPlaneRowStride(i,2,&vr);
 AImage_getPlanePixelStride(i,0,&ys);AImage_getPlanePixelStride(i,1,&us);AImage_getPlanePixelStride(i,2,&vs);
 if(!yp||!up||!vp)return {};bool rot=c.orientation==90||c.orientation==270;ow=rot?h:w;oh=rot?w:h;std::vector<uint8_t>rgb((size_t)ow*oh*3);
 for(int y=0;y<h;y++)for(int x=0;x<w;x++){
  int Y=yp[y*yr+x*ys]&255,U=up[(y/2)*ur+(x/2)*us]&255,V=vp[(y/2)*vr+(x/2)*vs]&255,C=std::max(0,Y-16),D=U-128,E=V-128;
  int R=std::clamp((298*C+409*E+128)>>8,0,255),G=std::clamp((298*C-100*D-208*E+128)>>8,0,255),B=std::clamp((298*C+516*D+128)>>8,0,255);
  int dx=x,dy=y;if(c.orientation==90){dx=h-1-y;dy=x;}else if(c.orientation==270){dx=y;dy=w-1-x;}else if(c.orientation==180){dx=w-1-x;dy=h-1-y;}dx=ow-1-dx;
  size_t p=((size_t)dy*ow+dx)*3;rgb[p]=R;rgb[p+1]=G;rgb[p+2]=B;
 }return rgb;
}
static void imageAvailable(void*ctx,AImageReader*r){
 auto*c=(Camera*)ctx;AImage*i=nullptr;if(AImageReader_acquireLatestImage(r,&i)!=AMEDIA_OK||!i)return;
 int w=0,h=0;auto rgb=convertYuv(*c,i,w,h);AImage_delete(i);if(rgb.empty())return;
 MpImagePtr mp=nullptr;char*err=nullptr;if(MpImageCreateFromUint8Data(kMpImageFormatSrgb,w,h,rgb.data(),(int)rgb.size(),&mp,&err)!=kMpOk){std::free(err);return;}
 MpHandLandmarkerResult result{};MpStatus status=MpHandLandmarkerDetectForVideo(c->landmarker,mp,nullptr,nowMs(),&result,&err);MpImageFree(mp);
 if(status!=kMpOk){c->app->status="TRACKING ERROR";std::free(err);return;}
 std::vector<HandPose>hands;
 for(uint32_t n=0;n<result.hand_landmarks_count&&n<2;n++){HandPose hnd;auto&list=result.hand_landmarks[n];for(uint32_t j=0;j<21&&j<list.landmarks_count;j++)hnd.points[j]={list.landmarks[j].x,list.landmarks[j].y,list.landmarks[j].z};
  if(n<result.handedness_count&&result.handedness[n].categories_count&&result.handedness[n].categories[0].category_name)hnd.handedness=result.handedness[n].categories[0].category_name;
  hnd.label=classifyHand(hnd);hands.push_back(hnd);}
 MpHandLandmarkerCloseResult(&result);{std::lock_guard<std::mutex>l(c->app->mutex);c->app->rgb=std::move(rgb);c->app->imageW=w;c->app->imageH=h;c->app->imageReady=true;c->app->hands=hands;}
 updateModes(*c->app,hands);
}
static void imageLoop(Camera*c){ALooper_prepare(ALOOPER_PREPARE_ALLOW_NON_CALLBACKS);AImageReader_ImageListener l{c,imageAvailable};AImageReader_setImageListener(c->reader,&l);while(!c->stop.load())ALooper_pollAll(40,nullptr,nullptr,nullptr);}
static void disconnected(void*ctx,ACameraDevice*){((Camera*)ctx)->app->status="CAMERA DISCONNECTED";}
static void camError(void*ctx,ACameraDevice*,int e){((Camera*)ctx)->app->status="CAMERA ERROR "+std::to_string(e);}
static void sessionReady(void*ctx,ACameraCaptureSession*s){auto*c=(Camera*)ctx;int id=0;if(c->request)ACameraCaptureSession_setRepeatingRequest(s,nullptr,1,&c->request,&id);}
static void sessionClosed(void*,ACameraCaptureSession*){}
static void sessionActive(void*ctx,ACameraCaptureSession*){((Camera*)ctx)->app->status="TRACKING ACTIVE";}
static bool startCamera(Camera&c){
 c.manager=ACameraManager_create();if(!c.manager)return false;ACameraIdList*ids=nullptr;if(ACameraManager_getCameraIdList(c.manager,&ids)!=ACAMERA_OK||!ids)return false;std::string id;
 for(int n=0;n<ids->numCameras;n++){ACameraMetadata*m=nullptr;if(ACameraManager_getCameraCharacteristics(c.manager,ids->cameraIds[n],&m)!=ACAMERA_OK)continue;ACameraMetadata_const_entry e{};
  if(ACameraMetadata_getConstEntry(m,ACAMERA_LENS_FACING,&e)==ACAMERA_OK&&e.data.u8[0]==ACAMERA_LENS_FACING_FRONT){id=ids->cameraIds[n];ACameraMetadata_const_entry o{};if(ACameraMetadata_getConstEntry(m,ACAMERA_SENSOR_ORIENTATION,&o)==ACAMERA_OK)c.orientation=o.data.i32[0];ACameraMetadata_free(m);break;}ACameraMetadata_free(m);}
 ACameraManager_deleteCameraIdList(ids);if(id.empty()){c.app->status="NO FRONT CAMERA";return false;}
 if(AImageReader_new(640,480,AIMAGE_FORMAT_YUV_420_888,3,&c.reader)!=AMEDIA_OK)return false;AImageReader_getWindow(c.reader,&c.readerWindow);if(!createLandmarker(c))return false;
 c.imageThread=std::thread(imageLoop,&c);ACameraDevice_StateCallbacks dc{&c,disconnected,camError};if(ACameraManager_openCamera(c.manager,id.c_str(),&dc,&c.device)!=ACAMERA_OK)return false;
 ACaptureSessionOutputContainer_create(&c.outputs);ACaptureSessionOutput_create(c.readerWindow,&c.output);ACaptureSessionOutputContainer_add(c.outputs,c.output);
 ACameraOutputTarget_create(c.readerWindow,&c.target);ACameraDevice_createCaptureRequest(c.device,TEMPLATE_PREVIEW,&c.request);ACaptureRequest_addTarget(c.request,c.target);
 ACameraCaptureSession_stateCallbacks sc{&c,sessionClosed,sessionReady,sessionActive};if(ACameraDevice_createCaptureSession(c.device,c.outputs,&sc,&c.session)!=ACAMERA_OK)return false;
 c.app->status="OPENING CAMERA";return true;
}
static void stopCamera(Camera&c){
 c.stop=true;if(c.session){ACameraCaptureSession_stopRepeating(c.session);ACameraCaptureSession_close(c.session);c.session=nullptr;}if(c.device){ACameraDevice_close(c.device);c.device=nullptr;}
 if(c.imageThread.joinable())c.imageThread.join();if(c.landmarker){char*e=nullptr;MpHandLandmarkerClose(c.landmarker,&e);std::free(e);c.landmarker=nullptr;}
 if(c.request)ACaptureRequest_free(c.request);if(c.target)ACameraOutputTarget_free(c.target);if(c.output)ACaptureSessionOutput_free(c.output);if(c.outputs)ACaptureSessionOutputContainer_free(c.outputs);
 if(c.reader)AImageReader_delete(c.reader);if(c.manager)ACameraManager_delete(c.manager);
}
static JNIEnv* envFor(JavaVM*vm,bool&attached){JNIEnv*e=nullptr;attached=false;if(vm->GetEnv((void**)&e,JNI_VERSION_1_6)!=JNI_OK){if(vm->AttachCurrentThread(&e,nullptr)==JNI_OK)attached=true;}return e;}
static bool permission(ANativeActivity*a){bool attached=false;JNIEnv*e=envFor(a->vm,attached);if(!e)return false;jclass c=e->GetObjectClass(a->clazz);jmethodID m=e->GetMethodID(c,"checkSelfPermission","(Ljava/lang/String;)I");jstring p=e->NewStringUTF("android.permission.CAMERA");bool ok=e->CallIntMethod(a->clazz,m,p)==0;e->DeleteLocalRef(p);e->DeleteLocalRef(c);if(attached)a->vm->DetachCurrentThread();return ok;}
static void requestPermission(ANativeActivity*a){bool attached=false;JNIEnv*e=envFor(a->vm,attached);if(!e)return;jclass c=e->GetObjectClass(a->clazz);jmethodID m=e->GetMethodID(c,"requestPermissions","([Ljava/lang/String;I)V");jclass sc=e->FindClass("java/lang/String");jobjectArray ar=e->NewObjectArray(1,sc,nullptr);jstring p=e->NewStringUTF("android.permission.CAMERA");e->SetObjectArrayElement(ar,0,p);e->CallVoidMethod(a->clazz,m,ar,4102);e->DeleteLocalRef(p);e->DeleteLocalRef(ar);e->DeleteLocalRef(sc);e->DeleteLocalRef(c);if(attached)a->vm->DetachCurrentThread();}
static void onCommand(android_app*n,int32_t cmd){auto*a=(App*)n->userData;if(cmd==APP_CMD_INIT_WINDOW&&n->window){a->windowReady=true;ANativeWindow_setBuffersGeometry(n->window,0,0,WINDOW_FORMAT_RGBA_8888);}else if(cmd==APP_CMD_TERM_WINDOW)a->windowReady=false;}
static int onInput(android_app*n,AInputEvent*e){auto*a=(App*)n->userData;if(AInputEvent_getType(e)!=AINPUT_EVENT_TYPE_MOTION)return 0;if((AMotionEvent_getAction(e)&AMOTION_EVENT_ACTION_MASK)!=AMOTION_EVENT_ACTION_DOWN)return 1;
 float x=AMotionEvent_getX(e,0)/std::max(1,a->width),y=AMotionEvent_getY(e,0)/std::max(1,a->height);if(y>.82f&&a->modes.size()==6){float margin=.025f,gap=.012f,bw=(1-2*margin-2*gap)/3;int col=std::clamp((int)((x-margin)/(bw+gap)),0,2),row=std::clamp((int)((y-.82f)/.075f),0,1);a->mode=row*3+col;a->status=a->modes[a->mode].description;}else if(a->mode==5&&y>.085f&&y<.13f&&x>.7f){a->recording=true;a->status="HOLD YOUR POSE";}return 1;}
void android_main(android_app*n){
 app_dummy();App a;a.native=n;a.customPath=std::string(n->activity->internalDataPath)+"/custom_pose.csv";loadTrg(a);loadCustom(a);nextTarget(a);
 Camera c;c.app=&a;c.modelPath=std::string(n->activity->internalDataPath)+"/hand_landmarker.task";
 n->userData=&a;n->onAppCmd=onCommand;n->onInputEvent=onInput;if(!permission(n->activity))requestPermission(n->activity);
 bool running=true,attempted=false;
 while(running){int events=0;android_poll_source*src=nullptr;while(ALooper_pollAll(0,nullptr,&events,(void**)&src)>=0){if(src)src->process(n,src);if(n->destroyRequested){running=false;break;}}
  if(a.windowReady){ANativeWindow_Buffer b{};if(ANativeWindow_lock(n->window,&b,nullptr)==0){a.width=b.width;a.height=b.height;ANativeWindow_unlockAndPost(n->window);}}
  if(a.windowReady&&!a.cameraStarted&&!attempted&&permission(n->activity)){attempted=true;if(copyAsset(n->activity->assetManager,"hand_landmarker.task",c.modelPath))a.cameraStarted=startCamera(c);if(!a.cameraStarted)a.status="CAMERA START FAILED";}
  if(a.windowReady)render(a);usleep(16000);
 }
 if(c.manager||c.reader||c.device)stopCamera(c);
}
