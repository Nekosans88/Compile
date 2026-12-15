cmake_minimum_required(VERSION 3.22)
project(unityprobe CXX)
set(CMAKE_CXX_STANDARD 17)
add_library(unityprobe SHARED unity_probe.cpp)
# Para texturas ASTC añade astcenc como subdirectorio y enlázalo:
# add_subdirectory(third_party/astc-encoder) ; target_link_libraries(unityprobe astcenc-native-static)
target_link_libraries(unityprobe log)
target_link_options(unityprobe PRIVATE -Wl,-z,max-page-size=16384)
