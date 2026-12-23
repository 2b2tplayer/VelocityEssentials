// 字符串读取单元（公开版不做混淆）
//
// 函数名保持 lx_de_a / lx_de_w 是为了兼容 lanyu_ac.cpp 的 SX / WX 宏；
// obf_strings.h 里存的就是明文，这里直接原样拷贝（count 含结尾 0）。

#include <cstddef>

extern "C" {

void lx_de_a(const unsigned char* plain, char* out, size_t count) {
    for (size_t i = 0; i + 1 < count; i++) {
        out[i] = (char) plain[i];
    }
}

void lx_de_w(const unsigned short* plain, wchar_t* out, size_t count) {
    for (size_t i = 0; i + 1 < count; i++) {
        out[i] = (wchar_t) plain[i];
    }
}

}
