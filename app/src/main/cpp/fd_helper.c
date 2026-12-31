#include <jni.h>
#include <fcntl.h>

JNIEXPORT jboolean JNICALL
Java_com_aioos_app_vm_NativeFdHelper_clearCloExec(JNIEnv *env, jclass clazz, jint fd) {
    (void)env;
    (void)clazz;
    int flags = fcntl(fd, F_GETFD);
    if (flags < 0) return JNI_FALSE;
    if (fcntl(fd, F_SETFD, flags & ~FD_CLOEXEC) < 0) return JNI_FALSE;
    return JNI_TRUE;
}
