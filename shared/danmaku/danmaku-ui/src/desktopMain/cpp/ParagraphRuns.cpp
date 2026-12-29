// Windows atlas bridge against the exact Skia headers used by Skiko 0.150.1.
// Skia objects are cloned/released by the already-loaded Skiko DLL, never deleted
// by this module's CRT. Paragraph virtual methods are compiled from real headers.
#define NOMINMAX
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <jni.h>
#include <atomic>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
#include "modules/skparagraph/include/Paragraph.h"
#include "modules/skparagraph/include/ParagraphPainter.h"

using skia::textlayout::Paragraph;
using skia::textlayout::ParagraphPainter;
static std::atomic<int> captures{0}, blobs{0}, paints{0}, fonts{0};
using Finalizer = void (*)(void*);
using GetFinalizer = jlong (JNICALL *)(JNIEnv*, jclass);
using ClonePaint = jlong (JNICALL *)(JNIEnv*, jclass, jlong);
template<class T> static T symbol(HMODULE module, const char* name) {
    auto pointer = GetProcAddress(module, name);
    if (!pointer) throw std::runtime_error(std::string("Missing actual Skiko JNI export: ") + name);
    return reinterpret_cast<T>(pointer);
}
static void fail(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
struct Op { int kind; jlong blob=0, paint=0; float x=0,y=0,z=0,w=0; };
struct Run { jlong font=0; std::vector<jshort> glyphs; std::vector<jfloat> positions, info; std::vector<jint> clusters; };
struct Capture final : ParagraphPainter {
    JNIEnv* env;
    ClonePaint clonePaint;
    ClonePaint cloneFont;
    Finalizer releaseBlob, releasePaint, releaseFont;
    std::vector<Op> ops;
    std::vector<Run> runs;
    int unsupported=0;
    explicit Capture(JNIEnv* e): env(e) {
        HMODULE module=GetModuleHandleW(L"skiko-windows-x64.dll");
        if (!module) throw std::runtime_error("Already-loaded skiko-windows-x64.dll module not found");
        clonePaint=symbol<ClonePaint>(module,"Java_org_jetbrains_skia_PaintKt_Paint_1nMakeClone");
        cloneFont=symbol<ClonePaint>(module,"Java_org_jetbrains_skia_FontKt_Font_1nMakeClone");
        releaseBlob=reinterpret_cast<Finalizer>(symbol<GetFinalizer>(module,"Java_org_jetbrains_skia_TextBlobKt_TextBlob_1nGetFinalizer")(env,nullptr));
        releasePaint=reinterpret_cast<Finalizer>(symbol<GetFinalizer>(module,"Java_org_jetbrains_skia_PaintKt_Paint_1nGetFinalizer")(env,nullptr));
        releaseFont=reinterpret_cast<Finalizer>(symbol<GetFinalizer>(module,"Java_org_jetbrains_skia_FontKt_Font_1nGetFinalizer")(env,nullptr));
        ++captures;
    }
    ~Capture() override {
        for (auto& op:ops) {
            if(op.blob) {releaseBlob(reinterpret_cast<void*>(op.blob));--blobs;}
            if(op.paint){releasePaint(reinterpret_cast<void*>(op.paint));--paints;}
        }
        for(auto& run:runs)if(run.font){releaseFont(reinterpret_cast<void*>(run.font));--fonts;}
        --captures;
    }
    jlong copyPaint(const SkPaint& paint) {
        jlong result=clonePaint(env,nullptr,reinterpret_cast<jlong>(&paint));
        if(!result)throw std::runtime_error("Skiko Paint clone returned null");
        ++paints; return result;
    }
    void drawTextBlob(const sk_sp<SkTextBlob>& blob,SkScalar x,SkScalar y,const SkPaintOrID& paint) override {
        auto p=std::get_if<SkPaint>(&paint);
        if(!p||!blob){++unsupported;return;}
        ops.push_back(Op{0});auto& op=ops.back();
        op.paint=copyPaint(*p);
        blob->ref();op.blob=reinterpret_cast<jlong>(blob.get());++blobs;
        op.x=x;op.y=y;
    }
    void drawTextShadow(const sk_sp<SkTextBlob>&,SkScalar,SkScalar,SkColor,SkScalar) override {++unsupported;}
    void drawRect(const SkRect& r,const SkPaintOrID& paint) override {
        auto p=std::get_if<SkPaint>(&paint);if(!p){++unsupported;return;}
        ops.push_back(Op{1});auto& op=ops.back();op.paint=copyPaint(*p);op.x=r.left();op.y=r.top();op.z=r.right();op.w=r.bottom();
    }
    void drawFilledRect(const SkRect&,const DecorationStyle&) override {++unsupported;}
    void drawPath(const SkPath&,const DecorationStyle&) override {++unsupported;}
    void drawLine(SkScalar,SkScalar,SkScalar,SkScalar,const DecorationStyle&) override {++unsupported;}
    void clipRect(const SkRect& r) override {ops.push_back(Op{2,0,0,r.left(),r.top(),r.right(),r.bottom()});}
    void translate(SkScalar x,SkScalar y) override {ops.push_back(Op{3,0,0,x,y});}
    void save() override {ops.push_back(Op{4});}
    void restore() override {ops.push_back(Op{5});}
    void visit(int line,const Paragraph::VisitorInfo* item) {
        if(!item)return;
        if(item->count<0||(item->count>0&&(!item->glyphs||!item->positions||!item->utf8Starts)))
            throw std::runtime_error("Incomplete native visitor run");
        runs.emplace_back();auto& run=runs.back();const SkFont& font=item->font;
        run.font=cloneFont(env,nullptr,reinterpret_cast<jlong>(&font));
        if(!run.font)throw std::runtime_error("Skiko Font clone returned null");
        ++fonts;
        run.info={static_cast<float>(line),item->origin.x(),item->origin.y(),item->advanceX,static_cast<float>(item->flags),
                  font.getSize(),font.getScaleX(),font.getSkewX(),static_cast<float>(font.isForceAutoHinting()),
                  static_cast<float>(font.isEmbeddedBitmaps()),static_cast<float>(font.isSubpixel()),static_cast<float>(font.isLinearMetrics()),
                  static_cast<float>(font.isEmbolden()),static_cast<float>(font.isBaselineSnap()),static_cast<float>(font.getEdging()),static_cast<float>(font.getHinting())};
        for(int i=0;i<item->count;++i){
            run.glyphs.push_back(static_cast<jshort>(item->glyphs[i]));
            run.positions.push_back(item->positions[i].x());run.positions.push_back(item->positions[i].y());
            run.clusters.push_back(static_cast<jint>(item->utf8Starts[i]));
        }
    }
};
static Capture* capture(jlong pointer) {
    if(!pointer)throw std::runtime_error("Closed/null capture handle");
    return reinterpret_cast<Capture*>(pointer);
}
static jfloatArray floats(JNIEnv* env,const std::vector<jfloat>& values){
    auto result=env->NewFloatArray(static_cast<jsize>(values.size()));
    if(result)env->SetFloatArrayRegion(result,0,static_cast<jsize>(values.size()),values.data());
    return result;
}
#define JNI(name) Java_me_paxton_yanamix_danmaku_ui_atlas_ParagraphRuns_##name
extern "C" JNIEXPORT jlong JNICALL JNI(nCapture)(JNIEnv* env,jclass,jlong paragraph) {
    try {
        if(!paragraph)throw std::runtime_error("Null Paragraph pointer");
        auto result=std::make_unique<Capture>(env);auto object=reinterpret_cast<Paragraph*>(paragraph);
        object->paint(result.get(),0,0);
        object->visit([&](int line,const Paragraph::VisitorInfo* info){result->visit(line,info);});
        return reinterpret_cast<jlong>(result.release());
    } catch(const std::exception& error){fail(env,error.what());return 0;}
}
extern "C" JNIEXPORT jintArray JNICALL JNI(nCounts)(JNIEnv* env,jclass,jlong handle){
    try{auto c=capture(handle);jint v[]={static_cast<jint>(c->ops.size()),static_cast<jint>(c->runs.size()),c->unsupported};
        auto out=env->NewIntArray(3);if(out)env->SetIntArrayRegion(out,0,3,v);return out;
    }catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI(nOp)(JNIEnv* env,jclass,jlong handle,jint index){
    try{const auto& o=capture(handle)->ops.at(index);return floats(env,{static_cast<float>(o.kind),o.x,o.y,o.z,o.w});}
    catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT jlong JNICALL JNI(nTakeBlob)(JNIEnv* env,jclass,jlong handle,jint index){
    try{auto& value=capture(handle)->ops.at(index).blob;auto result=value;value=0;if(result)--blobs;return result;}
    catch(const std::exception& e){fail(env,e.what());return 0;}
}
extern "C" JNIEXPORT jlong JNICALL JNI(nTakePaint)(JNIEnv* env,jclass,jlong handle,jint index){
    try{auto& value=capture(handle)->ops.at(index).paint;auto result=value;value=0;if(result)--paints;return result;}
    catch(const std::exception& e){fail(env,e.what());return 0;}
}
extern "C" JNIEXPORT jlong JNICALL JNI(nTakeFont)(JNIEnv* env,jclass,jlong handle,jint index){
    try{auto& value=capture(handle)->runs.at(index).font;auto result=value;value=0;if(result)--fonts;return result;}
    catch(const std::exception& e){fail(env,e.what());return 0;}
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI(nRunInfo)(JNIEnv* env,jclass,jlong handle,jint index){
    try{return floats(env,capture(handle)->runs.at(index).info);}catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI(nRunPositions)(JNIEnv* env,jclass,jlong handle,jint index){
    try{return floats(env,capture(handle)->runs.at(index).positions);}catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT jshortArray JNICALL JNI(nRunGlyphs)(JNIEnv* env,jclass,jlong handle,jint index){
    try{const auto& v=capture(handle)->runs.at(index).glyphs;auto out=env->NewShortArray(static_cast<jsize>(v.size()));
        if(out)env->SetShortArrayRegion(out,0,static_cast<jsize>(v.size()),v.data());return out;
    }catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT jintArray JNICALL JNI(nRunClusters)(JNIEnv* env,jclass,jlong handle,jint index){
    try{const auto& v=capture(handle)->runs.at(index).clusters;auto out=env->NewIntArray(static_cast<jsize>(v.size()));
        if(out)env->SetIntArrayRegion(out,0,static_cast<jsize>(v.size()),v.data());return out;
    }catch(const std::exception& e){fail(env,e.what());return nullptr;}
}
extern "C" JNIEXPORT void JNICALL JNI(nClose)(JNIEnv* env,jclass,jlong handle){
    try{delete capture(handle);}catch(const std::exception& e){fail(env,e.what());}
}
extern "C" JNIEXPORT jintArray JNICALL JNI(nAlive)(JNIEnv* env,jclass){
    jint values[]={captures.load(),blobs.load(),paints.load(),fonts.load()};auto out=env->NewIntArray(4);
    if(out)env->SetIntArrayRegion(out,0,4,values);return out;
}
