/*
 * Copyright 2026 The Vessel Authors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Provenance: independently authored for Vessel (clean-room). See PROVENANCE.md.
 */

#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cstdio>
#include <cstring>
#include <string>

extern "C" JNIEXPORT jint JNICALL
Java_io_github_jacksonlin_1labs_vessel_testguest_StorageProbe_nativeProbe(JNIEnv *env, jobject, jstring root, jstring value) {
    const char *r = env->GetStringUTFChars(root, nullptr);
    const char *v = env->GetStringUTFChars(value, nullptr);
    std::string dir(r), body(v);
    env->ReleaseStringUTFChars(root, r); env->ReleaseStringUTFChars(value, v);
    auto check = [&]() -> int {
        auto path = dir + "/native";
        int fd = open(path.c_str(), O_CREAT | O_TRUNC | O_RDWR, 0600);
        if (fd < 0) return 1;
        bool written = write(fd, body.data(), body.size()) == static_cast<ssize_t>(body.size());
        close(fd); if (!written) return 2;
        FILE *stream = fopen(path.c_str(), "r");
        if (!stream) return 3;
        char buf[256] = {};
        auto n = fread(buf, 1, sizeof(buf), stream); fclose(stream);
        if (std::string(buf, n) != body) return 4;
        int parent = open(dir.c_str(), O_RDONLY | O_DIRECTORY);
        if (parent < 0) return 5;
        fd = openat(parent, "./native", O_RDONLY); close(parent);
        if (fd < 0) return 6;
        close(fd);
        struct stat st{};
        if (stat(path.c_str(), &st) || st.st_size != static_cast<off_t>(body.size())) return 7;
        auto renamed = dir + "/native-moved";
        if (rename(path.c_str(), renamed.c_str())) return 8;
        auto link = dir + "/link";
        unlink(link.c_str());
        if (symlink("native-moved", link.c_str())) return 9;
        fd = open(link.c_str(), O_RDONLY);
        if (fd < 0) return 10;
        close(fd);
        if (unlink(link.c_str())) return 11;
        return 0;
    };
    return check();
}
