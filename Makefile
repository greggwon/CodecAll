CC      ?= cc
CFLAGS  ?= -std=c99 -O2 -Wall -Wextra -Wno-unused-parameter
CFLAGS  += -Iinclude -Isrc -D_DEFAULT_SOURCE $(EXTRA)
LDLIBS  += -lm

LIB_SRC := src/fft.c src/analysis.c src/synthesis.c src/wav.c \
           src/ambe2hr.c src/ambe2hr_tables.c src/tonedet.c src/fec.c src/fec_tables.c src/dstar.c src/dstar_tables.c src/dstar_enc_tables.c src/imbe.c src/imbe_tables.c src/gsm610.c src/codec.c src/ysf.c

# AMBE+2-compatible half-rate frame (US 8,359,197, in force in the US until
# ~2028-05-20; see docs/PATENTS.md). Off by default: build with `make HR=1`.
# Integer synthesiser for CPUs without an FPU (decoder per-sample path).
ifeq ($(FIXED),1)
LIB_SRC := $(filter-out src/synthesis.c,$(LIB_SRC)) src/synthesis_fx.c src/costab_fx.c
CFLAGS  += -DVOC_FIXED_SYNTH
endif

ifeq ($(HR),1)
CFLAGS  += -DVOC_ENABLE_AMBE2_HR
endif

# Faster encoder pitch search for small CPUs (~2x; pitch jumps 0.5% -> 0.7%).
ifeq ($(FAST),1)
CFLAGS  += -DAN_GRID=1.012f -DAN_MAXCAND=6 -DAN_REFINE_IT=14
endif

# M17 (Codec 2 3200/1600) through the LGPL libcodec2, linked unmodified.
# Build with `make C2=1` (e.g. after `brew install codec2`).
C2PREFIX ?= /opt/homebrew
ifeq ($(C2),1)
CFLAGS  += -DVOC_ENABLE_CODEC2 -I$(C2PREFIX)/include
LDLIBS  += -L$(C2PREFIX)/lib -lcodec2
endif
# Object and library directories can be redirected (the CodecAll Xcode
# project builds its own universal copy: make lib LIBDIR=... OBJDIR=...).
LIBDIR  ?= build
OBJDIR  ?= $(LIBDIR)/obj
LIB_OBJ := $(patsubst src/%.c,$(OBJDIR)/%.o,$(LIB_SRC))
LIB     := $(LIBDIR)/libvocals.a

TESTS   := build/test_sine build/test_tones build/test_hr build/test_fec build/test_imbe build/test_gsm

.PHONY: all lib test speech clean install uninstall jni jni-host jni-all linux windows shared-libs app run-app build/vocals.pc

PREFIX  ?= /usr/local
DESTDIR ?=
VERSION := 0.12.0
PC_REQ  := $(if $(filter 1,$(C2)),codec2,)

all: $(LIB) build/vocodec build/vocompare build/rewind_cap build/hb_cap build/ysf_cap build/ysf_decode build/nxdn_cap build/p25_cap build/dstar_cap build/vocals.pc build/example_minimal $(TESTS)

lib: $(LIB)

build:
	mkdir -p build

$(OBJDIR):
	mkdir -p $@

$(OBJDIR)/%.o: src/%.c | $(OBJDIR)
	$(CC) $(CFLAGS) -c -o $@ $<

# Rebuild everything when the feature flags change (HR, C2, FAST, FIXED, EXTRA).
$(OBJDIR)/.flags: FORCE | $(OBJDIR)
	@echo '$(CC) $(CFLAGS) $(LDLIBS)' | cmp -s - $@ || echo '$(CC) $(CFLAGS) $(LDLIBS)' > $@
FORCE:

$(LIB) $(LIB_OBJ) build/vocodec build/vocompare build/example_minimal $(TESTS): $(OBJDIR)/.flags

$(LIB): $(LIB_OBJ)
	rm -f $@ && ar rcs $@ $(LIB_OBJ)

build/vocodec: tools/vocodec.c $(LIB) | build
	$(CC) $(CFLAGS) -o $@ $< $(LIB) $(LDLIBS)

# Receive-only BrandMeister Rewind capture (network tool, not in the library).
build/rewind_cap: tools/rewind_cap.c tools/sha256.h | build
	$(CC) $(CFLAGS) -o $@ $<

build/hb_cap: tools/hb_cap.c tools/sha256.h | build
	$(CC) $(CFLAGS) -o $@ $<

build/ysf_cap: tools/ysf_cap.c | build
	$(CC) $(CFLAGS) -o $@ $<

# A YSF capture (.ysc) to a WAV through voc_ysf_decode (needs HR=1 to decode).
build/ysf_decode: tools/ysf_decode.c $(LIB) | build
	$(CC) $(CFLAGS) -o $@ $< $(LIB) $(LDLIBS)

build/nxdn_cap: tools/nxdn_cap.c | build
	$(CC) $(CFLAGS) -o $@ $<

build/p25_cap: tools/p25_cap.c | build
	$(CC) $(CFLAGS) -o $@ $<

build/dstar_cap: tools/dstar_cap.c | build
	$(CC) $(CFLAGS) -o $@ $<

build/vocompare: tools/vocompare.c $(LIB) | build
	$(CC) $(CFLAGS) -o $@ $< $(LIB) $(LDLIBS)

# Builds with the public headers only, as an installed user would.
build/example_minimal: examples/minimal.c $(LIB) | build
	$(CC) -std=c99 -O2 -Wall -Wextra -D_DEFAULT_SOURCE -Iinclude -o $@ $< $(LIB) $(LDLIBS)

build/vocals.pc: Makefile | build
	printf '%s\n' 'prefix=$(PREFIX)' 'libdir=$${prefix}/lib' \
	  'includedir=$${prefix}/include/vocals' '' 'Name: vocals' \
	  'Description: Clean-room multiband-excitation vocoder' \
	  'Version: $(VERSION)' 'Requires.private: $(PC_REQ)' \
	  'Cflags: -I$${includedir}' 'Libs: -L$${libdir} -lvocals' \
	  'Libs.private: -lm' > $@

install: $(LIB) build/vocodec build/vocals.pc
	install -d $(DESTDIR)$(PREFIX)/lib/pkgconfig $(DESTDIR)$(PREFIX)/include/vocals $(DESTDIR)$(PREFIX)/bin
	install -m 644 $(LIB) $(DESTDIR)$(PREFIX)/lib/
	install -m 644 include/voc.h include/voc_codec.h include/voc_ysf.h $(DESTDIR)$(PREFIX)/include/vocals/
	install -m 644 build/vocals.pc $(DESTDIR)$(PREFIX)/lib/pkgconfig/
	install -m 755 build/vocodec $(DESTDIR)$(PREFIX)/bin/

uninstall:
	rm -f $(DESTDIR)$(PREFIX)/lib/libvocals.a $(DESTDIR)$(PREFIX)/lib/pkgconfig/vocals.pc \
	  $(DESTDIR)$(PREFIX)/bin/vocodec
	rm -rf $(DESTDIR)$(PREFIX)/include/vocals

# Java binding (java/): the JNI library and build/vocals.jar (the binding and
# the EchoTest example), for Linux and macOS; Windows and Android build the
# JNI library through CMake (-DVOCALS_JNI=ON). The library sources go into
# the shared object directly, compiled position-independent. The jars carry
# the library at org/wonderly/vocals/native/PLATFORM/ (NativeLibrary.java
# unpacks it to a private temp directory when it is not on
# java.library.path), so `java -jar` needs nothing else. On macOS it is
# one universal (arm64 + x86_64) library under native/macos.
UNAME   := $(shell uname -s)
ifeq ($(UNAME),Darwin)
JAVA_HOME ?= $(shell /usr/libexec/java_home)
JNI_OS  := darwin
JNI_LIB := build/libvocals_jni.dylib
JNI_ARCH := -arch arm64 -arch x86_64
JNI_PLATFORM := macos
else
JAVA_HOME ?= $(shell dirname $$(dirname $$(readlink -f $$(command -v javac))))
JNI_OS  := linux
JNI_LIB := build/libvocals_jni.so
JNI_ARCH :=
JNI_PLATFORM := linux-$(shell uname -m | sed 's/amd64/x86_64/; s/arm64/aarch64/')
endif
JNI_RES := org/wonderly/vocals/native
# Every platform's library is collected here; the jars carry all of them.
NATIVE  := build/native/$(JNI_PLATFORM)/$(notdir $(JNI_LIB))
JAVA_SRC := $(wildcard java/src/org/wonderly/vocals/*.java) java/examples/EchoTest.java

jni: $(JNI_LIB) build/vocals.jar

# Only this machine's JNI library, in build/native (the Omnivox desktop
# build runs this itself before packing the libraries into its jar).
jni-host: $(NATIVE)

# Linux (x86_64, aarch64) and Windows (x86_64) libraries too, built in a
# Debian container (tools/jni_cross.sh; needs Docker running), then the
# jars again with every platform in them.
jni-all: $(NATIVE)
	docker run --rm -v "$(CURDIR)":/src -w /src debian:bookworm sh tools/jni_cross.sh $(if $(filter 1,$(HR)),1,0)
	rm -f build/vocals.jar build/codecall.jar
	$(MAKE) build/vocals.jar build/codecall.jar

# The codecs as a shared library any program can load: C, C++, Python, C#
# (docs/INTEGRATION.md). Add HR=1 for DMR, YSF and NXDN (docs/PATENTS.md).
#
#   make linux HR=1     on Linux (a PC or a Raspberry Pi): build/linux/libvocals.so
#   make windows HR=1   on Linux or WSL with MinGW-w64: build/windows/vocals.dll
#                       (sudo apt install gcc-mingw-w64-x86-64)
#
# Each folder also gets the headers. Only the public voc_* functions are
# exported (tools/vocals.map, tools/vocals.def).
LINUX_DIR   ?= build/linux
WINDOWS_DIR ?= build/windows
MINGW       ?= x86_64-w64-mingw32-gcc
SHARED_HDRS := include/voc_codec.h include/voc_ysf.h
HR_NOTE      = $(if $(filter 1,$(HR)),, (no half-rate modes: add HR=1 for DMR, YSF and NXDN))

linux:
	@[ "$$(uname -s)" = Linux ] || [ "$(origin CC)" = "command line" ] || { echo "make linux runs on Linux (a PC, a Raspberry Pi, or WSL)."; exit 1; }
	mkdir -p $(LINUX_DIR)
	$(CC) $(CFLAGS) -fPIC -shared -s -Wl,--version-script=tools/vocals.map -o $(LINUX_DIR)/libvocals.so $(LIB_SRC) $(LDLIBS)
	cp $(SHARED_HDRS) $(LINUX_DIR)/
	@echo "built $(LINUX_DIR)/libvocals.so$(HR_NOTE)"

windows:
	@command -v $(MINGW) >/dev/null || { echo "make windows needs MinGW-w64: sudo apt install gcc-mingw-w64-x86-64 (Linux or WSL), or brew install mingw-w64 (Mac)."; exit 1; }
	mkdir -p $(WINDOWS_DIR)
	$(MINGW) $(CFLAGS) -D_USE_MATH_DEFINES -shared -static-libgcc -s -o $(WINDOWS_DIR)/vocals.dll $(LIB_SRC) tools/vocals.def -Wl,--out-implib,$(WINDOWS_DIR)/vocals.lib $(LDLIBS)
	cp $(SHARED_HDRS) $(WINDOWS_DIR)/
	@echo "built $(WINDOWS_DIR)/vocals.dll$(HR_NOTE)"

# All three from a Mac or any machine with Docker, into build/shared-libs/:
# windows-x86_64, linux-x86_64 and linux-aarch64 (a Raspberry Pi), with HR=1.
shared-libs:
	docker run --rm -v "$(CURDIR)":/src -w /src debian:bookworm sh tools/shared_libs.sh $(if $(filter 0,$(HR)),0,1)

$(NATIVE): $(JNI_LIB)
	mkdir -p $(dir $@) && cp $< $@

$(JNI_LIB): java/jni/vocals_jni.c $(LIB_SRC) $(OBJDIR)/.flags | build
	$(CC) $(CFLAGS) $(JNI_ARCH) -fPIC -shared -I"$(JAVA_HOME)/include" -I"$(JAVA_HOME)/include/$(JNI_OS)" \
	  -o $@ java/jni/vocals_jni.c $(LIB_SRC) $(LDLIBS)

# The binding runs on Java 8 and newer.
build/vocals.jar: $(JAVA_SRC) $(NATIVE) | build
	rm -rf build/java && "$(JAVA_HOME)/bin/javac" --release 8 -nowarn -d build/java $(JAVA_SRC)
	mkdir -p build/java/$(JNI_RES) && cp -R build/native/ build/java/$(JNI_RES)/
	"$(JAVA_HOME)/bin/jar" cfe $@ EchoTest -C build/java .

# Desktop app (java/app, the CodecAll layout in Swing): build/codecall.jar,
# one jar with the app, the binding, the JNI library and
# org.wonderly.awt.Packer (from PACKER_JAR) merged in: `java -jar
# build/codecall.jar`. `make app HR=1` for the DMR, YSF and NXDN vocoders.
PACKER_JAR ?= $(HOME)/.m2/repository/Packer/Packer/2.0.1/Packer-2.0.1.jar
APP_SRC := $(wildcard java/src/org/wonderly/vocals/*.java) $(wildcard java/app/org/wonderly/vocals/app/*.java)

app: build/codecall.jar

build/codecall.jar: $(APP_SRC) $(NATIVE) $(PACKER_JAR) | build
	rm -rf build/app && mkdir -p build/app && cd build/app && "$(JAVA_HOME)/bin/jar" xf "$(PACKER_JAR)" org
	"$(JAVA_HOME)/bin/javac" --release 11 -cp build/app -d build/app $(APP_SRC)
	mkdir -p build/app/$(JNI_RES) && cp -R build/native/ build/app/$(JNI_RES)/
	printf 'Main-Class: org.wonderly.vocals.app.CodecAll\n' > build/app.mf
	"$(JAVA_HOME)/bin/jar" cfm $@ build/app.mf -C build/app .

run-app: app
	"$(JAVA_HOME)/bin/java" --enable-native-access=ALL-UNNAMED -jar build/codecall.jar

build/test_%: tests/test_%.c $(LIB) | build
	$(CC) $(CFLAGS) -o $@ $< $(LIB) $(LDLIBS)

test: all
	@for t in $(TESTS); do ./$$t || exit 1; done
	./build/example_minimal
ifeq ($(HR),1)
	./build/test_sine -m hr
	./build/example_minimal hr72
endif

speech: all
	./tests/run_speech.sh

clean:
	rm -rf build src/*.o
