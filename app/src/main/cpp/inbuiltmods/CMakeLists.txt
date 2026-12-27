cmake_minimum_required(VERSION 3.22)
project(inbuiltmods LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(inbuiltmods SHARED
    src/common/transition.cpp
    src/zoom/zoom.cpp
    src/fps/fps.cpp
    src/netstats/netstats.cpp
    src/snaplook/snaplook.cpp
    src/freelook/freelook.cpp
    src/armor/armor.cpp
    src/potion/potion.cpp
    src/fullbright/fullbright.cpp
    src/nametag/nametag.cpp
    src/tablist/tablist.cpp
    src/attackhook/attackhook.cpp
    src/autototem/autototem.cpp
    src/autoclicker/autoclicker.cpp
    src/norender/norender.cpp
    src/esp/esp.cpp
    src/friends/friends.cpp
    src/deathpoint/deathpoint.cpp
    src/viewmodel/viewmodel.cpp
    src/chunkborders/chunkborders.cpp
)

target_include_directories(inbuiltmods PRIVATE 
    src
    ${CMAKE_CURRENT_SOURCE_DIR}/../preloader/src
)

find_library(log-lib log)
find_library(egl-lib EGL)
find_library(android-lib android)

target_link_libraries(inbuiltmods
    PRIVATE
    preloader
    ${log-lib}
    ${egl-lib}
    ${android-lib}
)
