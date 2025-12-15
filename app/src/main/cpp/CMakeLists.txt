cmake_minimum_required(VERSION 3.10.2)
project(nativequic)

# Create native library 'nativequic' with source file native_quic.cpp
add_library(nativequic SHARED native_quic.cpp)

find_library(log-lib log)

# Make any local include/headers available (quick test path when copying msquic headers
# into app/src/main/cpp/include)
include_directories(${CMAKE_SOURCE_DIR}/include)

# Try to import a prebuilt libmsquic from jniLibs for the current ABI (quick local test).
# If present, import it as an IMPORTED shared library and link; otherwise fall back
# to linking only log-lib (or rely on MSQUIC_ROOT handling below).
set(MSQUIC_JNILIB ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libmsquic.so)
if(EXISTS ${MSQUIC_JNILIB})
	add_library(msquic SHARED IMPORTED)
	set_target_properties(msquic PROPERTIES IMPORTED_LOCATION ${MSQUIC_JNILIB})
	target_link_libraries(nativequic msquic ${log-lib})
	target_compile_definitions(nativequic PRIVATE MSQUIC_ENABLED=1)
else()
	target_link_libraries(nativequic ${log-lib})
endif()

# Optional: link against a prebuilt msquic library if provided.
# To enable, pass -DMSQUIC_ROOT=/path/to/msquic/install when configuring via CMake
if(DEFINED MSQUIC_ROOT)
	message(STATUS "MSQUIC root provided: ${MSQUIC_ROOT}")
	set(MSQUIC_INCLUDE_DIR "${MSQUIC_ROOT}/include")
	set(MSQUIC_LIB_DIR "${MSQUIC_ROOT}/lib")
	include_directories(${MSQUIC_INCLUDE_DIR})
	# Expect a static or shared lib named msquic (libmsquic.a or libmsquic.so)
	find_library(MSQUIC_LIB msquic HINTS ${MSQUIC_LIB_DIR})
	if(MSQUIC_LIB)
		target_link_libraries(nativequic ${MSQUIC_LIB})
		target_compile_definitions(nativequic PRIVATE MSQUIC_ENABLED=1)
	else()
		message(WARNING "MSQUIC library not found in ${MSQUIC_LIB_DIR}; building without msquic")
	endif()
endif()
