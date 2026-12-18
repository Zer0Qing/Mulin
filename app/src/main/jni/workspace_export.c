#include <fcntl.h>
#include <jni.h>
#include <sys/stat.h>

// The caller owns the descriptor and keeps it open for this synchronous check.
JNIEXPORT jboolean JNICALL
Java_io_zer0_muse_workspace_NativeExportAppend_append(
        JNIEnv *env, jobject receiver, jint fd, jboolean enable) {
    (void)env;
    (void)receiver;
    struct stat info;
    if (fd < 0 || fstat(fd, &info) != 0 || !S_ISREG(info.st_mode)) return JNI_FALSE;
    const int flags = fcntl(fd, F_GETFL);
    if (flags < 0 || (flags & O_ACCMODE) != O_RDWR) return JNI_FALSE;
    if (flags & O_APPEND) return JNI_TRUE;
    if (!enable || fcntl(fd, F_SETFL, flags | O_APPEND) != 0) return JNI_FALSE;
    return fcntl(fd, F_GETFL) == (flags | O_APPEND) ? JNI_TRUE : JNI_FALSE;
}
