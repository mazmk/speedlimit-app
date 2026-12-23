// JNI bridge for NativeEngine.kt.
#include <jni.h>

#include <memory>
#include <string>
#include <vector>

#include "../engine/engine.h"

using namespace speedbreaker;

namespace {

JavaVM* gVm = nullptr;

class JavaPlatform : public Platform {
 public:
  JavaPlatform(JNIEnv* env, jobject callbacks) : callbacks_(env->NewGlobalRef(callbacks)) {
    jclass type = env->GetObjectClass(callbacks);
    lookupUid_ = env->GetMethodID(type, "lookupUid", "(I[BI[BI)I");
    protect_ = env->GetMethodID(type, "protect", "(I)Z");
    onFatal_ = env->GetMethodID(type, "onFatal", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(type);
  }

  ~JavaPlatform() override {
    // Runs on the thread that stops the engine, which is a Java thread.
    if (JNIEnv* env = current()) env->DeleteGlobalRef(callbacks_);
  }

  void onThreadStart() override {
    JNIEnv* env = nullptr;
    gVm->AttachCurrentThread(&env, nullptr);
  }
  void onThreadStop() override { gVm->DetachCurrentThread(); }

  int lookupUid(const FlowKey& flow) override {
    JNIEnv* env = current();
    if (env == nullptr) return kUnknownUid;
    jbyteArray local = bytes(env, flow.local.ip);
    jbyteArray remote = bytes(env, flow.remote.ip);
    int uid = kUnknownUid;
    if (local != nullptr && remote != nullptr) {
      uid = env->CallIntMethod(callbacks_, lookupUid_, jint{flow.protocol}, local,
                               jint{flow.local.port}, remote, jint{flow.remote.port});
    }
    if (failed(env)) uid = kUnknownUid;
    // These threads never return to Java, so local references must be freed by hand.
    env->DeleteLocalRef(local);
    env->DeleteLocalRef(remote);
    return uid;
  }

  bool protect(int fd) override {
    JNIEnv* env = current();
    if (env == nullptr) return false;
    const bool ok = env->CallBooleanMethod(callbacks_, protect_, jint{fd}) == JNI_TRUE;
    return !failed(env) && ok;
  }

  void onFatal(const std::string& reason) override {
    JNIEnv* env = current();
    if (env == nullptr) return;
    jstring text = env->NewStringUTF(reason.c_str());
    env->CallVoidMethod(callbacks_, onFatal_, text);
    failed(env);
    env->DeleteLocalRef(text);
  }

 private:
  static JNIEnv* current() {
    void* env = nullptr;
    return gVm->GetEnv(&env, JNI_VERSION_1_6) == JNI_OK ? static_cast<JNIEnv*>(env) : nullptr;
  }

  static bool failed(JNIEnv* env) {
    if (!env->ExceptionCheck()) return false;
    env->ExceptionClear();
    return true;
  }

  static jbyteArray bytes(JNIEnv* env, const IpAddress& ip) {
    const auto size = static_cast<jsize>(ip.size());
    jbyteArray array = env->NewByteArray(size);
    if (array != nullptr) {
      env->SetByteArrayRegion(array, 0, size, reinterpret_cast<const jbyte*>(ip.bytes));
    }
    return array;
  }

  jobject callbacks_;
  jmethodID lookupUid_, protect_, onFatal_;
};

std::vector<std::string> strings(JNIEnv* env, jobjectArray array) {
  std::vector<std::string> out;
  const jsize count = env->GetArrayLength(array);
  for (jsize i = 0; i < count; ++i) {
    auto item = static_cast<jstring>(env->GetObjectArrayElement(array, i));
    const char* text = env->GetStringUTFChars(item, nullptr);
    if (text != nullptr) {
      out.emplace_back(text);
      env->ReleaseStringUTFChars(item, text);
    }
    env->DeleteLocalRef(item);
  }
  return out;
}

// Layout: see EngineRules.encode().
Rules rulesFrom(JNIEnv* env, jlongArray array) {
  std::vector<jlong> v(static_cast<size_t>(env->GetArrayLength(array)));
  env->GetLongArrayRegion(array, 0, static_cast<jsize>(v.size()), v.data());
  Rules rules;
  rules.globalDown = v.at(0);
  rules.globalUp = v.at(1);
  for (size_t i = 2; i + 3 < v.size(); i += 4) {
    rules.apps[static_cast<int>(v[i])] = {v[i + 1] != 0, v[i + 2], v[i + 3]};
  }
  return rules;
}

Engine* engineFrom(jlong handle) { return reinterpret_cast<Engine*>(handle); }

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*) {
  gVm = vm;
  return JNI_VERSION_1_6;
}

#define METHOD(type, name) \
  JNIEXPORT type JNICALL Java_com_mazmk_speedbreaker_networking_NativeEngine_##name

METHOD(jlong, nativeStart)
(JNIEnv* env, jobject, jint tunFd, jint mtu, jobjectArray virtualDns, jobjectArray dnsServers,
 jlongArray rules, jobject callbacks) {
  EngineConfig config;
  config.tunFd = tunFd;
  config.mtu = mtu;
  config.virtualDns = strings(env, virtualDns);
  config.dnsServers = strings(env, dnsServers);
  config.rules = rulesFrom(env, rules);
  auto platform = std::make_unique<JavaPlatform>(env, callbacks);
  return reinterpret_cast<jlong>(new Engine(std::move(config), std::move(platform)));
}

METHOD(void, nativeSetRules)(JNIEnv* env, jobject, jlong handle, jlongArray rules) {
  engineFrom(handle)->setRules(rulesFrom(env, rules));
}

METHOD(void, nativeReplaceTunnel)(JNIEnv*, jobject, jlong handle, jint tunFd) {
  engineFrom(handle)->replaceTunnel(tunFd);
}

METHOD(void, nativeOnNetworkChanged)
(JNIEnv* env, jobject, jlong handle, jobjectArray dnsServers, jboolean resetFlows) {
  engineFrom(handle)->onNetworkChanged(strings(env, dnsServers), resetFlows == JNI_TRUE);
}

METHOD(jlongArray, nativeStats)(JNIEnv* env, jobject, jlong handle, jint timeoutMillis) {
  Stats stats;
  if (!engineFrom(handle)->stats(&stats, timeoutMillis)) return nullptr;
  std::vector<jlong> out = {static_cast<jlong>(stats.droppedDatagrams), stats.tcpFlows,
                            stats.udpFlows};
  for (const AppStats& app : stats.apps) {
    out.push_back(app.uid);
    out.push_back(static_cast<jlong>(app.downBytes));
    out.push_back(static_cast<jlong>(app.upBytes));
    out.push_back(static_cast<jlong>(app.refused));
  }
  jlongArray array = env->NewLongArray(static_cast<jsize>(out.size()));
  if (array != nullptr) {
    env->SetLongArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
  }
  return array;
}

METHOD(void, nativeStop)(JNIEnv*, jobject, jlong handle) { delete engineFrom(handle); }

}  // extern "C"
