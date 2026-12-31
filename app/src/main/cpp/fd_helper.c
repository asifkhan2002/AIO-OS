#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <signal.h>
#include <errno.h>

extern char **environ;

JNIEXPORT jboolean JNICALL
Java_com_aioos_app_vm_NativeFdHelper_clearCloExec(JNIEnv *env, jclass clazz, jint fd) {
    (void)env;
    (void)clazz;
    int flags = fcntl(fd, F_GETFD);
    if (flags < 0) return JNI_FALSE;
    if (fcntl(fd, F_SETFD, flags & ~FD_CLOEXEC) < 0) return JNI_FALSE;
    return JNI_TRUE;
}

/**
 * Spawns a native process preserving specific file descriptors (keepFds) across execve,
 * bypassing Java ProcessBuilder's closeDescriptors().
 * Returns jintArray { childPid, stdoutReadFd } or { -1, errno } on failure.
 */
JNIEXPORT jintArray JNICALL
Java_com_aioos_app_vm_NativeFdHelper_spawnWithFds(
    JNIEnv *env,
    jclass clazz,
    jobjectArray jArgv,
    jstring jLdLibraryPath,
    jstring jLdPreload,
    jintArray jKeepFds
) {
    (void)clazz;
    jsize argc = (*env)->GetArrayLength(env, jArgv);
    char **argv = calloc((size_t)argc + 1, sizeof(char *));
    for (jsize i = 0; i < argc; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, jArgv, i);
        const char *utf = (*env)->GetStringUTFChars(env, s, NULL);
        argv[i] = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, s, utf);
        (*env)->DeleteLocalRef(env, s);
    }

    const char *ldPath = jLdLibraryPath ? (*env)->GetStringUTFChars(env, jLdLibraryPath, NULL) : NULL;
    const char *ldPreload = jLdPreload ? (*env)->GetStringUTFChars(env, jLdPreload, NULL) : NULL;

    jsize keepCount = jKeepFds ? (*env)->GetArrayLength(env, jKeepFds) : 0;
    jint *keepPtr = keepCount > 0 ? (*env)->GetIntArrayElements(env, jKeepFds, NULL) : NULL;

    int pipefd[2];
    if (pipe(pipefd) != 0) {
        int err = errno;
        if (keepPtr) (*env)->ReleaseIntArrayElements(env, jKeepFds, keepPtr, JNI_ABORT);
        if (ldPath) (*env)->ReleaseStringUTFChars(env, jLdLibraryPath, ldPath);
        if (ldPreload) (*env)->ReleaseStringUTFChars(env, jLdPreload, ldPreload);
        for (jsize i = 0; i < argc; i++) free(argv[i]);
        free(argv);
        jintArray res = (*env)->NewIntArray(env, 2);
        jint vals[2] = {-1, err};
        (*env)->SetIntArrayRegion(env, res, 0, 2, vals);
        return res;
    }

    pid_t pid = fork();
    if (pid == 0) {
        // Child process
        close(pipefd[0]);
        dup2(pipefd[1], STDOUT_FILENO);
        dup2(pipefd[1], STDERR_FILENO);
        if (pipefd[1] > STDERR_FILENO) {
            close(pipefd[1]);
        }

        int devNull = open("/dev/null", O_RDONLY);
        if (devNull >= 0) {
            dup2(devNull, STDIN_FILENO);
            if (devNull > STDERR_FILENO) close(devNull);
        }

        // Clear FD_CLOEXEC on kept FDs
        for (jsize k = 0; k < keepCount; k++) {
            int kfd = keepPtr[k];
            int fl = fcntl(kfd, F_GETFD);
            if (fl >= 0) {
                fcntl(kfd, F_SETFD, fl & ~FD_CLOEXEC);
            }
        }

        // Close all other FDs > 2
        long maxFd = sysconf(_SC_OPEN_MAX);
        if (maxFd < 0 || maxFd > 4096) maxFd = 4096;
        for (int fd = 3; fd < (int)maxFd; fd++) {
            int keep = 0;
            for (jsize k = 0; k < keepCount; k++) {
                if (keepPtr[k] == fd) {
                    keep = 1;
                    break;
                }
            }
            if (!keep) {
                close(fd);
            }
        }

        if (ldPath) {
            setenv("LD_LIBRARY_PATH", ldPath, 1);
        }
        if (ldPreload) {
            setenv("LD_PRELOAD", ldPreload, 1);
        }

        execv(argv[0], argv);
        _exit(127);
    }

    // Parent process
    close(pipefd[1]);
    if (keepPtr) (*env)->ReleaseIntArrayElements(env, jKeepFds, keepPtr, JNI_ABORT);
    if (ldPath) (*env)->ReleaseStringUTFChars(env, jLdLibraryPath, ldPath);
    if (ldPreload) (*env)->ReleaseStringUTFChars(env, jLdPreload, ldPreload);
    for (jsize i = 0; i < argc; i++) free(argv[i]);
    free(argv);

    jintArray res = (*env)->NewIntArray(env, 2);
    jint vals[2] = {(jint)pid, (jint)pipefd[0]};
    (*env)->SetIntArrayRegion(env, res, 0, 2, vals);
    return res;
}

JNIEXPORT jint JNICALL
Java_com_aioos_app_vm_NativeFdHelper_waitForPid(JNIEnv *env, jclass clazz, jint pid) {
    (void)env;
    (void)clazz;
    int status = 0;
    while (waitpid((pid_t)pid, &status, 0) < 0) {
        if (errno != EINTR) return -1;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

JNIEXPORT void JNICALL
Java_com_aioos_app_vm_NativeFdHelper_killPid(JNIEnv *env, jclass clazz, jint pid) {
    (void)env;
    (void)clazz;
    if (pid > 0) {
        kill((pid_t)pid, SIGTERM);
    }
}
