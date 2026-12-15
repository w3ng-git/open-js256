LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := js256
LOCAL_SRC_FILES := stream.c thermalsr.c
LOCAL_CFLAGS := -std=c11 -Wall -Wextra -Werror
LOCAL_LDLIBS := -lm
include $(BUILD_SHARED_LIBRARY)
