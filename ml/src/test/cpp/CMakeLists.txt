# Host build of the native unit tests (no JNI, no Android):
#   cmake -S ml/src/test/cpp -B build/native-test && cmake --build build/native-test -j2 && ctest --test-dir build/native-test
cmake_minimum_required(VERSION 3.22.1)
project(kiku_native_test C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(LLAMA_BUILD_COMMON   ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS     OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)
set(GGML_METAL           OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS    OFF CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp llama.cpp)

enable_testing()

add_executable(prompt_budget_test prompt_budget_test.cpp)
target_compile_options(prompt_budget_test PRIVATE -UNDEBUG)
add_test(NAME prompt_budget_test COMMAND prompt_budget_test)

add_executable(chat_prompt_test chat_prompt_test.cpp ../../main/cpp/chat_prompt.cpp)
target_include_directories(chat_prompt_test PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/include
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/common
    ${CMAKE_CURRENT_SOURCE_DIR}/../../../llama.cpp/ggml/include)
target_link_libraries(chat_prompt_test PRIVATE llama-common)
target_compile_definitions(chat_prompt_test PRIVATE TEMPLATE_DIR="${CMAKE_CURRENT_SOURCE_DIR}/templates")
target_compile_options(chat_prompt_test PRIVATE -UNDEBUG)
add_test(NAME chat_prompt_test COMMAND chat_prompt_test)
