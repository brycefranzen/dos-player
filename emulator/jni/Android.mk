# Builds libdosemu.so: the DOSBox Pure core plus the app's native frontend
# (frontend.cpp: JNI, video to ANativeWindow, AAudio, input, save states).
LOCAL_PATH := $(call my-dir)
DBP_DIR    := $(LOCAL_PATH)/../third_party/dosbox-pure

DBP_SOURCES := $(wildcard \
	$(DBP_DIR)/*.cpp \
	$(DBP_DIR)/src/*.cpp \
	$(DBP_DIR)/src/*/*.cpp \
	$(DBP_DIR)/src/*/*/*.cpp)

DBP_CFLAGS := -DNDEBUG -O2 -fno-ident -std=c++11 -fpic -fomit-frame-pointer -fexceptions \
	-Wno-address-of-packed-member -Wno-format -Wno-switch -Wno-everything \
	-fvisibility=hidden -ffunction-sections -fdata-sections -pthread -D__LIBRETRO__

include $(CLEAR_VARS)
LOCAL_MODULE       := dosemu
LOCAL_SRC_FILES    := $(DBP_SOURCES:$(LOCAL_PATH)/%=%) frontend.cpp
LOCAL_C_INCLUDES   := $(DBP_DIR)/include $(DBP_DIR)/libretro-common/include
LOCAL_CPPFLAGS     := $(DBP_CFLAGS)
LOCAL_LDFLAGS      := -Wl,--gc-sections -Wl,-z,max-page-size=16384
LOCAL_LDLIBS       := -llog -landroid -laaudio -lz
LOCAL_CPP_FEATURES := rtti exceptions
LOCAL_ARM_MODE     := arm
include $(BUILD_SHARED_LIBRARY)
