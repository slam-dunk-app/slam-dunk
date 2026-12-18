#!/usr/bin/env bash
# Builds OpenCV's native library for this computer, in the version the app uses, so that the app's
# calibration code runs here as it does on a phone (the app ships OpenCV built for phones only).
#
#   ./build_opencv.sh ~/opencv-desktop      # takes about ten minutes; needs cmake, g++, a JDK, python3
#
# Then: export VAMR_OPENCV_NATIVE=~/opencv-desktop/native
set -euo pipefail

dir=$(realpath -m "${1:?where to build}")
here=$(cd "$(dirname "$0")" && pwd)
version=$(sed -n 's/^opencv = "\(.*\)"/\1/p' "$here/../android/gradle/libs.versions.toml")
mkdir -p "$dir" && cd "$dir"
[ -d "opencv-$version" ] || curl -sL "https://github.com/opencv/opencv/archive/refs/tags/$version.tar.gz" | tar xz
export JAVA_HOME=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
cmake -S "opencv-$version" -B build -DCMAKE_BUILD_TYPE=Release \
    -DBUILD_LIST=core,imgproc,imgcodecs,calib3d,features2d,flann,objdetect,java \
    -DBUILD_SHARED_LIBS=OFF -DBUILD_FAT_JAVA_LIB=ON -DBUILD_JAVA=ON \
    -DBUILD_TESTS=OFF -DBUILD_PERF_TESTS=OFF -DBUILD_EXAMPLES=OFF -DBUILD_opencv_apps=OFF \
    -DBUILD_opencv_python2=OFF -DBUILD_opencv_python3=OFF \
    -DWITH_FFMPEG=OFF -DWITH_GTK=OFF -DWITH_QT=OFF -DWITH_OPENCL=OFF -DWITH_IPP=OFF -DWITH_ITT=OFF \
    -DWITH_TIFF=OFF -DWITH_WEBP=OFF -DWITH_OPENEXR=OFF -DWITH_JASPER=OFF -DWITH_OPENJPEG=OFF \
    -DWITH_V4L=OFF -DWITH_GSTREAMER=OFF -DWITH_1394=OFF -DWITH_ADE=OFF -DWITH_PROTOBUF=OFF \
    -DBUILD_PNG=ON -DBUILD_ZLIB=ON -DBUILD_JPEG=ON
cmake --build build --target opencv_java -j"${JOBS:-4}"
mkdir -p native
# The app's loader asks for this name.
cp build/lib/libopencv_java*.so native/libopencv_java4.so
echo "export VAMR_OPENCV_NATIVE=$dir/native"
