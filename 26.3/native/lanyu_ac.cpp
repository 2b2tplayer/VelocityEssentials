// 澜屿反作弊核心（Windows x64，混淆构建）
//
// 由模组 jar 在运行时释放并加载（JNA 调用），只负责"采集"，不做判定：
//   MOD |<模块完整路径>          已加载模块
//   PROC|<进程名>                运行中的进程
//   HOOK|<函数>|<hook 类型>      被 inline hook 的敏感 API
//   THREAD|<起始地址>            起始地址不在任何模块内的线程（注入线程）
//   FLAG|<标记>                  运行时标记（调试器 / 内存模块 / 幽灵模块 …）
//
// 设备码采集（lx2，用于和 JVM 侧结果交叉校验，也是最终 HWID 的输入）：
//   GUID  |MachineGuid          直接读注册表（绕过 reg.exe，JVM 侧被 hook 时会不一致）
//   VOL   |系统盘卷序列号
//   SMBIOS|主板 UUID             GetSystemFirmwareTable('RSMB') 解析 SMBIOS Type 1
//   MAC   |第一块物理网卡
//   CPU   |厂商标识 + 签名
//   DISK  |物理磁盘序列号        IOCTL_STORAGE_QUERY_PROPERTY
//
// 混淆要点：
//   1) 导出名改为无意义短名 lx0 / lx1 / lx2；
//   2) 所有特征字符串（DLL 名、API 名、注册表路径、标记名、协议前缀）编译期 XOR 加密，
//      只在运行时展开，静态扫描看不到 "MachineGuid" / "GetAsyncKeyState" 之类的关键词；
//   3) /GL /LTCG 全程序优化 + 不生成 PDB，符号与字符串都不易被直接提取。
//
// 编译（VS x64 开发者环境，obf.cpp 必须单独编译且不加 /GL）：
//   cl /c /O2 /EHsc /std:c++17 /utf-8 obf.cpp
//   cl /c /O2 /GL /EHsc /std:c++17 /utf-8 lanyu_ac.cpp
//   link /DLL /LTCG /OPT:REF /OPT:ICF /DEBUG:NONE /OUT:wutil_x64.dll
//        lanyu_ac.obj obf.obj psapi.lib advapi32.lib iphlpapi.lib
//
// 说明：客户端检测永远可以被绕过，这里的价值是"提高作弊成本 + 给举报提供证据"，
// 真正的封禁判定放在代理的 scan.yml（改规则不用重新发模组）。

#ifndef _WIN32_WINNT
#define _WIN32_WINNT 0x0601
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <psapi.h>
#include <tlhelp32.h>
#include <iphlpapi.h>
#include <winioctl.h>
#include <winternl.h>
#include <bcrypt.h>
#include <wincrypt.h>
#include <intrin.h>
#include <vector>
#include <string>
#include <cstring>
#include <cstdio>

#include "obf_strings.h"

#pragma comment(lib, "psapi.lib")
#pragma comment(lib, "advapi32.lib")
#pragma comment(lib, "iphlpapi.lib")
#pragma comment(lib, "bcrypt.lib")
#pragma comment(lib, "crypt32.lib")

// 字符串密文表由 obf_strings.h 提供（源码里不存在任何特征明文），
// 解密实现放在 obf.cpp 且不参与 /GL，避免 LTCG 折叠出明文常量。
extern "C" {
void lx_de_a(const unsigned char* encrypted, char* out, size_t count);
void lx_de_w(const unsigned short* encrypted, wchar_t* out, size_t count);
}

namespace {

/** 深度反调试（PEB / NtQueryInformationProcess / 硬件断点），定义在文件末尾 */
bool DeepDebugger();

std::string DecA(const unsigned char* encrypted, size_t count) {
    std::string out(count - 1, '\0');
    lx_de_a(encrypted, out.data(), count);
    return out;
}

std::wstring DecW(const unsigned short* encrypted, size_t count) {
    std::wstring out(count - 1, L'\0');
    lx_de_w(encrypted, out.data(), count);
    return out;
}

#define SX(a) (DecA(a, sizeof(a)))
#define WX(a) (DecW(a, sizeof(a) / sizeof(unsigned short)))

std::string WideToUtf8(const wchar_t* text) {
    if (!text || !text[0]) return "";
    int len = WideCharToMultiByte(CP_UTF8, 0, text, -1, nullptr, 0, nullptr, nullptr);
    if (len <= 1) return "";
    std::string out(len - 1, '\0');
    WideCharToMultiByte(CP_UTF8, 0, text, -1, out.data(), len - 1, nullptr, nullptr);
    return out;
}

// 行内不能出现换行和分隔符，否则代理侧解析会错位
std::string Sanitize(std::string value) {
    for (char& c : value) {
        if (c == '\r' || c == '\n' || c == '|') c = ' ';
    }
    return value;
}

std::string Hex(ULONG_PTR value) {
    char buffer[32];
    sprintf_s(buffer, "0x%llX", (unsigned long long) value);
    return buffer;
}

struct Writer {
    std::string buffer;
    int limit;

    void emit(const std::string& line) {
        if ((int) buffer.size() + (int) line.size() + 2 >= limit) return;
        buffer += line;
        buffer += '\n';
    }
};

// ----------------------------------------------------------------------
// 模块 / 进程 / hook
// ----------------------------------------------------------------------

void collectModules(Writer& out) {
    HMODULE modules[1024];
    DWORD needed = 0;
    if (!EnumProcessModulesEx(GetCurrentProcess(), modules, sizeof(modules), &needed,
                              LIST_MODULES_ALL)) {
        out.emit(SX(lanyu_obf::kS_modFail));
        return;
    }
    DWORD count = needed / sizeof(HMODULE);
    if (count > 1024) count = 1024;
    for (DWORD i = 0; i < count; i++) {
        wchar_t path[MAX_PATH] = {0};
        DWORD chars = GetModuleFileNameExW(GetCurrentProcess(), modules[i], path, MAX_PATH);
        if (chars == 0) {
            // 手工映射（manual mapping）注入的模块通常拿不到文件路径
            out.emit(SX(lanyu_obf::kS_mem));
            continue;
        }
        std::string utf8 = Sanitize(WideToUtf8(path));
        out.emit(SX(lanyu_obf::kS_mod) + utf8);
        // 路径在磁盘上不存在 = 幽灵模块（内存加载后删文件 / 伪造路径）
        if (GetFileAttributesW(path) == INVALID_FILE_ATTRIBUTES) {
            out.emit(SX(lanyu_obf::kS_phantom));
        }
    }
}

void collectProcesses(Writer& out) {
    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snapshot == INVALID_HANDLE_VALUE) {
        out.emit(SX(lanyu_obf::kS_procFail));
        return;
    }
    PROCESSENTRY32W entry{};
    entry.dwSize = sizeof(entry);
    if (Process32FirstW(snapshot, &entry)) {
        do {
            out.emit(SX(lanyu_obf::kS_proc) + Sanitize(WideToUtf8(entry.szExeFile)));
        } while (Process32NextW(snapshot, &entry));
    }
    CloseHandle(snapshot);
}

bool LooksHooked(const unsigned char* code, std::string& kind) {
    if (code[0] == 0xE9) { kind = SX(lanyu_obf::kS_jmp32); return true; }
    if (code[0] == 0xEB) { kind = SX(lanyu_obf::kS_jmp8); return true; }
    if (code[0] == 0xFF && code[1] == 0x25) { kind = SX(lanyu_obf::kS_jmpQ); return true; }
    if (code[0] == 0x48 && code[1] == 0xB8 && code[12] == 0xFF && code[13] == 0xE0) {
        kind = SX(lanyu_obf::kS_jmpRax); return true;
    }
    return false;
}

bool EqualsNoCase(const std::string& left, const std::string& right);

// ----------------------------------------------------------------------
// inline hook 误报过滤
//
// Windows 系统 DLL 里大量 API 本身就是转发桩：
//   FF 25 <disp32>            jmp qword ptr [rip+disp]
//   48 FF 25 <disp32>         jmp qword ptr [rip+disp]
//   E9 <rel32> / EB <rel8>    jmp
//   48 B8 <imm64> FF E0       mov rax, imm64; jmp rax
// 它们最终都落在 System32 / WinSxS 的真实实现上，不能当 hook。
// 只有跳转链最终落到系统模块之外（注入模块 / 私有内存）才算 inline hook。
// ----------------------------------------------------------------------

inline void LowerAscii(std::wstring& text) {
    for (wchar_t& ch : text) {
        if (ch >= L'A' && ch <= L'Z') ch = (wchar_t) (ch + 32);
    }
}

/** 地址是否落在 Windows 系统目录（System32 / SysWOW64 / WinSxS）内的模块 */
bool IsSystemImage(ULONG_PTR address) {
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS
                            | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            (LPCWSTR) address, &module)
        || !module) {
        return false;   // 不属于任何模块：注入 / 堆上的代码
    }
    wchar_t path[MAX_PATH] = {0};
    DWORD length = GetModuleFileNameW(module, path, MAX_PATH);
    if (!length) return false;
    std::wstring lower(path, length);
    LowerAscii(lower);

    static std::wstring systemDir;
    static std::wstring winsxsDir;
    if (systemDir.empty()) {
        wchar_t buffer[MAX_PATH] = {0};
        if (GetSystemDirectoryW(buffer, MAX_PATH)) {
            systemDir.assign(buffer);
            LowerAscii(systemDir);
            if (!systemDir.empty() && systemDir.back() != L'\\') systemDir.push_back(L'\\');
        }
        if (GetWindowsDirectoryW(buffer, MAX_PATH)) {
            winsxsDir.assign(buffer);
            LowerAscii(winsxsDir);
            if (!winsxsDir.empty() && winsxsDir.back() != L'\\') winsxsDir.push_back(L'\\');
            winsxsDir += L"winsxs\\";
        }
    }
    if (!systemDir.empty() && lower.rfind(systemDir, 0) == 0) return true;
    if (!winsxsDir.empty() && lower.rfind(winsxsDir, 0) == 0) return true;
    return false;
}

/** 读一个指针值；目标内存不可读时返回 false */
bool ReadPointerSafe(ULONG_PTR address, ULONG_PTR& value) {
    MEMORY_BASIC_INFORMATION info{};
    if (!VirtualQuery((LPCVOID) address, &info, sizeof(info))) return false;
    if (info.State != MEM_COMMIT) return false;
    if ((info.Protect & PAGE_NOACCESS) || (info.Protect & PAGE_GUARD)) return false;
    value = *(const ULONG_PTR*) address;
    return true;
}

/** 解析入口第一条跳转的目标（转发桩也走这里） */
bool FirstJumpTarget(ULONG_PTR address, ULONG_PTR& target) {
    const unsigned char* code = (const unsigned char*) address;
    if (code[0] == 0xE9) {
        LONG rel = *(const LONG*) (code + 1);
        target = (ULONG_PTR) ((LONGLONG) address + 5 + rel);
        return true;
    }
    if (code[0] == 0xEB) {
        target = (ULONG_PTR) ((LONGLONG) address + 2 + (signed char) code[1]);
        return true;
    }
    if (code[0] == 0xFF && code[1] == 0x25) {
        LONG disp = *(const LONG*) (code + 2);
        return ReadPointerSafe((ULONG_PTR) ((LONGLONG) address + 6 + disp), target);
    }
    if (code[0] == 0x48 && code[1] == 0xFF && code[2] == 0x25) {
        LONG disp = *(const LONG*) (code + 3);
        return ReadPointerSafe((ULONG_PTR) ((LONGLONG) address + 7 + disp), target);
    }
    if (code[0] == 0x48 && code[1] == 0xB8 && code[12] == 0xFF && code[13] == 0xE0) {
        target = *(const ULONG_PTR*) (code + 2);
        return true;
    }
    return false;
}

/** 跳转链最终是否落在系统模块之外（真正的 inline hook）；系统转发桩返回 false */
bool IsExternalInlineHook(ULONG_PTR address) {
    ULONG_PTR current = address;
    for (int hop = 0; hop < 4; hop++) {
        if (!IsSystemImage(current)) {
            return true;
        }
        ULONG_PTR next = 0;
        if (!FirstJumpTarget(current, next)) {
            return false;   // 已落到系统模块里的真实实现
        }
        current = next;
    }
    return !IsSystemImage(current);
}

// 设备码采集用到的 API：这些函数被 hook 基本只有一个目的——伪造 HWID
bool IsHwidApi(const char* name) {
    static const std::vector<std::string> names = {
            SX(lanyu_obf::kS_regGetValue),
            SX(lanyu_obf::kS_getVolumeInfo),
            SX(lanyu_obf::kS_deviceIo),
            SX(lanyu_obf::kS_firmwareTable),
            SX(lanyu_obf::kS_adapters),
    };
    for (const std::string& candidate : names) {
        if (EqualsNoCase(name, candidate)) return true;
    }
    return false;
}

// 检查常见"作弊会接管"的 API 是否被 inline hook（只记录，不直接判定为作弊：
// 输入法、录屏、显卡 overlay 也会 hook，交给代理按规则判断）。
// 其中设备码采集相关的 API 单独打 HWID_API_HOOK 标记：正常软件不会去 hook 它们。
void collectHooks(Writer& out) {
    struct Target {
        std::wstring module;
        std::string function;
        bool hwidSensitive;
    };
    // 每次调用重建，模块名/函数名都是运行时解密出来的，静态字节里没有明文
    std::vector<Target> targets = {
            {WX(lanyu_obf::kW_user32), SX(lanyu_obf::kS_ak), false},
            {WX(lanyu_obf::kW_user32), SX(lanyu_obf::kS_ks), false},
            {WX(lanyu_obf::kW_user32), SX(lanyu_obf::kS_kbs), false},
            {WX(lanyu_obf::kW_kernel32), SX(lanyu_obf::kS_rpm), false},
            {WX(lanyu_obf::kW_ntdll), SX(lanyu_obf::kS_nrvm), false},
            {WX(lanyu_obf::kW_ntdll), SX(lanyu_obf::kS_nqsi), false},
            {WX(lanyu_obf::kW_kernel32), SX(lanyu_obf::kS_qpc), false},
            {WX(lanyu_obf::kW_advapi32), SX(lanyu_obf::kS_regGetValue), true},
            {WX(lanyu_obf::kW_kernel32), SX(lanyu_obf::kS_getVolumeInfo), true},
            {WX(lanyu_obf::kW_kernel32), SX(lanyu_obf::kS_deviceIo), true},
            {WX(lanyu_obf::kW_kernel32), SX(lanyu_obf::kS_firmwareTable), true},
            {WX(lanyu_obf::kW_iphlpapi), SX(lanyu_obf::kS_adapters), true},
    };
    bool hwidHook = false;
    for (const Target& target : targets) {
        HMODULE module = GetModuleHandleW(target.module.c_str());
        if (!module) continue;
        FARPROC address = GetProcAddress(module, target.function.c_str());
        if (!address) continue;
        std::string kind;
        if (LooksHooked((unsigned char*) address, kind)
            && IsExternalInlineHook((ULONG_PTR) address)) {
            out.emit(SX(lanyu_obf::kS_hook) + target.function + "|" + kind);
            if (target.hwidSensitive) hwidHook = true;
        }
    }
    if (hwidHook) out.emit(SX(lanyu_obf::kS_hwidApi));
}

// ----------------------------------------------------------------------
// 运行时检测：调试器 / 不在模块内的线程起始地址
// ----------------------------------------------------------------------

void collectDebugger(Writer& out) {
    BOOL remote = FALSE;
    if (IsDebuggerPresent()
        || (CheckRemoteDebuggerPresent(GetCurrentProcess(), &remote) && remote)
        || DeepDebugger()) {
        out.emit(SX(lanyu_obf::kS_dbg));
    }
}

// 枚举 PEB 视角下已加载模块的地址范围
bool collectModuleRanges(std::vector<std::pair<ULONG_PTR, ULONG_PTR>>& ranges) {
    HMODULE modules[1024];
    DWORD needed = 0;
    if (!EnumProcessModulesEx(GetCurrentProcess(), modules, sizeof(modules), &needed,
                              LIST_MODULES_ALL)) {
        return false;
    }
    DWORD count = needed / sizeof(HMODULE);
    if (count > 1024) count = 1024;
    for (DWORD i = 0; i < count; i++) {
        MODULEINFO info{};
        if (GetModuleInformation(GetCurrentProcess(), modules[i], &info, sizeof(info))) {
            ULONG_PTR base = (ULONG_PTR) info.lpBaseOfDll;
            ranges.push_back({base, base + info.SizeOfImage});
        }
    }
    return !ranges.empty();
}

// 线程起始地址落在任何已加载模块之外 = 极可能是注入器创建的线程
// （CreateRemoteThread / 反射式注入的入口都不在 exe/dll 的映像范围内）。
void collectThreads(Writer& out) {
    std::vector<std::pair<ULONG_PTR, ULONG_PTR>> ranges;
    if (!collectModuleRanges(ranges)) {
        return;
    }

    using NtQueryInformationThreadFn = LONG(NTAPI*)(HANDLE, int, PVOID, ULONG, PULONG);
    HMODULE ntdll = GetModuleHandleW(WX(lanyu_obf::kW_ntdll).c_str());
    if (!ntdll) return;
    auto query = (NtQueryInformationThreadFn) GetProcAddress(ntdll, SX(lanyu_obf::kS_nqit).c_str());
    if (!query) return;

    HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPTHREAD, 0);
    if (snapshot == INVALID_HANDLE_VALUE) return;
    DWORD pid = GetCurrentProcessId();
    THREADENTRY32 entry{};
    entry.dwSize = sizeof(entry);
    if (Thread32First(snapshot, &entry)) {
        do {
            if (entry.th32OwnerProcessID != pid) continue;
            HANDLE thread = OpenThread(THREAD_QUERY_LIMITED_INFORMATION, FALSE, entry.th32ThreadID);
            if (!thread) {
                thread = OpenThread(THREAD_QUERY_INFORMATION, FALSE, entry.th32ThreadID);
            }
            if (!thread) continue;
            PVOID start = nullptr;
            // ThreadQuerySetWin32StartAddress = 9
            if (query(thread, 9, &start, sizeof(start), nullptr) == 0 && start) {
                ULONG_PTR address = (ULONG_PTR) start;
                bool inside = false;
                for (const auto& range : ranges) {
                    if (address >= range.first && address < range.second) {
                        inside = true;
                        break;
                    }
                }
                if (!inside) {
                    out.emit(SX(lanyu_obf::kS_thread) + Hex(address));
                }
            }
            CloseHandle(thread);
        } while (Thread32Next(snapshot, &entry));
    }
    CloseHandle(snapshot);
}

// ----------------------------------------------------------------------
// 隐藏映像 / PEB 完整性 / IAT hook
// ----------------------------------------------------------------------

bool LooksLikeImage(const unsigned char* base, SIZE_T regionSize, SIZE_T& imageSize) {
    if (!base || regionSize < 0x1000) return false;
    if (base[0] != 'M' || base[1] != 'Z') return false;
    LONG offset = *(const LONG*) (base + 0x3C);
    if (offset < 0x40 || (SIZE_T) offset + 0x58 > regionSize) return false;
    const unsigned char* nt = base + offset;
    if (nt[0] != 'P' || nt[1] != 'E' || nt[2] != 0 || nt[3] != 0) return false;
    auto* headers = (const IMAGE_NT_HEADERS*) nt;
    unsigned short sections = headers->FileHeader.NumberOfSections;
    imageSize = headers->OptionalHeader.SizeOfImage;
    // 排除手写/伪造的最小 PE 结构：节表与映像尺寸都必须合理
    if (sections < 1 || sections > 96) return false;
    if (imageSize < 0x1000 || imageSize > 0x8000000) return false;
    return true;
}

// 映像里至少要有一段可执行内存，纯数据映射（如内存里的压缩包）不算
bool HasExecutableRegion(ULONG_PTR base, SIZE_T imageSize) {
    ULONG_PTR end = base + imageSize;
    ULONG_PTR cursor = base;
    while (cursor < end) {
        MEMORY_BASIC_INFORMATION region{};
        if (VirtualQuery((LPCVOID) cursor, &region, sizeof(region)) != sizeof(region)) return false;
        DWORD protect = region.Protect;
        if (region.State == MEM_COMMIT && !(protect & PAGE_NOACCESS) && !(protect & PAGE_GUARD)
            && (protect & (PAGE_EXECUTE | PAGE_EXECUTE_READ | PAGE_EXECUTE_READWRITE
                           | PAGE_EXECUTE_WRITECOPY))) {
            return true;
        }
        ULONG_PTR next = (ULONG_PTR) region.BaseAddress + region.RegionSize;
        if (next <= cursor) return false;
        cursor = next;
    }
    return false;
}

// 扫描本进程私有内存中"看起来是 PE 映像、却不在 PEB 模块链里"的区域：
// 反射式注入、手工映射、摘链模块的映像都落在这里（正常 LoadLibrary 的映像是 MEM_IMAGE）。
void collectHiddenImages(const std::vector<std::pair<ULONG_PTR, ULONG_PTR>>& ranges, Writer& out) {
    SYSTEM_INFO info{};
    GetSystemInfo(&info);
    ULONG_PTR address = (ULONG_PTR) info.lpMinimumApplicationAddress;
    ULONG_PTR maximum = (ULONG_PTR) info.lpMaximumApplicationAddress;
    int found = 0;
    while (address < maximum && found < 16) {
        MEMORY_BASIC_INFORMATION region{};
        if (VirtualQuery((LPCVOID) address, &region, sizeof(region)) != sizeof(region)) break;
        ULONG_PTR base = (ULONG_PTR) region.BaseAddress;
        ULONG_PTR next = base + region.RegionSize;
        if (next <= address) break;
        address = next;
        if (region.State != MEM_COMMIT || region.Type == MEM_IMAGE) continue;
        if (region.Protect == 0 || (region.Protect & PAGE_NOACCESS) || (region.Protect & PAGE_GUARD)) {
            continue;
        }
        SIZE_T imageSize = 0;
        if (!LooksLikeImage((const unsigned char*) base, region.RegionSize, imageSize)) continue;
        if (!HasExecutableRegion(base, imageSize)) continue;
        bool known = false;
        for (const auto& range : ranges) {
            if (base >= range.first && base < range.second) {
                known = true;
                break;
            }
        }
        if (known) continue;
        out.emit(SX(lanyu_obf::kS_image) + Hex(base));
        found++;
    }
}

// PEB / PEB_LDR_DATA 的最小子集（winternl.h 里的结构字段名不全，这里按 x64 布局自行声明）
struct LanyuLdrData {
    ULONG Length;
    BOOLEAN Initialized;
    PVOID SsHandle;
    LIST_ENTRY InLoadOrderModuleList;
    LIST_ENTRY InMemoryOrderModuleList;
    LIST_ENTRY InInitializationOrderModuleList;
};

struct LanyuPeb {
    BYTE Reserved1[2];
    BYTE BeingDebugged;
    BYTE Reserved2[1];
    PVOID Reserved3[2];
    LanyuLdrData* Ldr;
};

// PEB 加载器链完整性：Flink/Blink 双向不一致、三条链数量不同、或与系统 API 枚举结果不符
void collectLoaderIntegrity(Writer& out) {
    auto* peb = (LanyuPeb*) __readgsqword(0x60);
    if (!peb || !peb->Ldr) return;
    LIST_ENTRY* loadHead = &peb->Ldr->InLoadOrderModuleList;
    LIST_ENTRY* memoryHead = &peb->Ldr->InMemoryOrderModuleList;

    int loadCount = 0;
    int memoryCount = 0;
    bool broken = false;
    for (LIST_ENTRY* entry = loadHead->Flink; entry && entry != loadHead && loadCount < 4096;
         entry = entry->Flink) {
        if (entry->Flink->Blink != entry || entry->Blink->Flink != entry) {
            broken = true;
            break;
        }
        loadCount++;
    }
    for (LIST_ENTRY* entry = memoryHead->Flink; entry && entry != memoryHead && memoryCount < 4096;
         entry = entry->Flink) {
        memoryCount++;
    }

    int psapiCount = 0;
    HMODULE modules[1024];
    DWORD needed = 0;
    if (EnumProcessModulesEx(GetCurrentProcess(), modules, sizeof(modules), &needed,
                             LIST_MODULES_ALL)) {
        DWORD total = needed / sizeof(HMODULE);
        if (total <= 1024) {
            psapiCount = (int) total;
        }
    }
    if (broken || loadCount != memoryCount || (psapiCount > 0 && loadCount != psapiCount)) {
        out.emit(SX(lanyu_obf::kS_unlinked));
    }
}

bool StartsWithNoCase(const char* text, const char* prefix) {
    for (int i = 0; prefix[i]; i++) {
        char a = text[i];
        if (!a) return false;
        if (a >= 'A' && a <= 'Z') a = (char) (a + 32);
        char b = prefix[i];
        if (b >= 'A' && b <= 'Z') b = (char) (b + 32);
        if (a != b) return false;
    }
    return true;
}

// api-ms-win-* / ext-ms-win-* 是 API Set 虚拟库名，导入在加载时被重定向到真正的宿主 DLL，
// GetProcAddress 解析结果天然与导入槽不同，不能当作 hook 处理。
bool IsApiSetLibrary(const char* name) {
    return StartsWithNoCase(name, "api-ms-win") || StartsWithNoCase(name, "ext-ms-win");
}

// IAT hook：导入项指向的地址与 GetProcAddress 解析结果不一致，说明有人改写了导入表
// （例如把 jvm.dll / javaw.exe 的某个 API 转到自己的 DLL）。
void collectIatHooks(Writer& out) {
    HMODULE modules[1024];
    DWORD needed = 0;
    if (!EnumProcessModulesEx(GetCurrentProcess(), modules, sizeof(modules), &needed,
                              LIST_MODULES_ALL)) {
        return;
    }
    int count = (int) (needed / sizeof(HMODULE));
    if (count > 1024) count = 1024;
    int found = 0;
    for (int m = 0; m < count && found < 16; m++) {
        auto* base = (unsigned char*) modules[m];
        auto* dos = (IMAGE_DOS_HEADER*) base;
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) continue;
        auto* nt = (IMAGE_NT_HEADERS*) (base + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE) continue;
        DWORD importRva =
                nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT].VirtualAddress;
        if (!importRva) continue;
        auto* descriptor = (IMAGE_IMPORT_DESCRIPTOR*) (base + importRva);
        for (int d = 0; descriptor->Name && d < 512 && found < 16; descriptor++, d++) {
            if (!descriptor->OriginalFirstThunk) continue;
            const char* library = (const char*) (base + descriptor->Name);
            if (IsApiSetLibrary(library)) continue;
            HMODULE target = GetModuleHandleA(library);
            if (!target) continue;
            auto* names = (IMAGE_THUNK_DATA*) (base + descriptor->OriginalFirstThunk);
            auto* thunks = (IMAGE_THUNK_DATA*) (base + descriptor->FirstThunk);
            for (int i = 0; names[i].u1.AddressOfData && found < 16; i++) {
                if (names[i].u1.Ordinal & IMAGE_ORDINAL_FLAG) continue;
                ULONG_PTR actual = (ULONG_PTR) thunks[i].u1.Function;
                if (!actual) continue;
                auto* imported = (IMAGE_IMPORT_BY_NAME*) (base + names[i].u1.AddressOfData);
                FARPROC expected = GetProcAddress(target, (LPCSTR) imported->Name);
                if (!expected) continue;
                if ((ULONG_PTR) expected != actual) {
                    out.emit(SX(lanyu_obf::kS_iat) + Sanitize(library) + "|"
                             + Sanitize((const char*) imported->Name));
                    // 导入表里被改写的偏偏是设备码采集 API：设备码伪装程序的典型手法
                    if (IsHwidApi((const char*) imported->Name)) {
                        out.emit(SX(lanyu_obf::kS_hwidApi));
                    }
                    found++;
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 设备码采集（lx2）
// ----------------------------------------------------------------------

// MachineGuid：直接调用注册表 API，不经过 reg.exe / 子进程，JVM 侧被 hook 时会比对出差异
std::string readMachineGuid() {
    wchar_t buffer[256] = {0};
    DWORD size = sizeof(buffer) - sizeof(wchar_t);
    LSTATUS status = RegGetValueW(HKEY_LOCAL_MACHINE,
                                  WX(lanyu_obf::kW_crypto).c_str(),
                                  WX(lanyu_obf::kW_machineguid).c_str(),
                                  RRF_RT_REG_SZ,
                                  nullptr, buffer, &size);
    if (status != ERROR_SUCCESS) return "";
    return Sanitize(WideToUtf8(buffer));
}

std::string readVolumeSerial() {
    wchar_t root[MAX_PATH] = {0};
    if (!GetSystemDirectoryW(root, MAX_PATH)) return "";
    if (root[1] == L':') {
        root[2] = L'\\';
        root[3] = L'\0';
    } else {
        return "";
    }
    DWORD serial = 0;
    if (!GetVolumeInformationW(root, nullptr, 0, &serial, nullptr, nullptr, nullptr, 0)) {
        return "";
    }
    char out[16];
    sprintf_s(out, "%08X", (unsigned) serial);
    return out;
}

// SMBIOS Type 1 里的系统 UUID（主板 UUID），全 0 / 全 F 视为无效
std::string readSmbiosUuid() {
    DWORD size = GetSystemFirmwareTable('RSMB', 0, nullptr, 0);
    if (size < 16) return "";
    std::vector<unsigned char> buffer(size);
    if (GetSystemFirmwareTable('RSMB', 0, buffer.data(), size) != size) return "";
    const unsigned char* cursor = buffer.data() + 8;  // 跳过 RawSMBIOSData 头
    const unsigned char* end = buffer.data() + size;
    while (cursor + 4 <= end) {
        unsigned char type = cursor[0];
        unsigned char length = cursor[1];
        if (length < 4) break;
        const unsigned char* next = cursor + length;
        const unsigned char* text = next;
        while (text + 1 < end && !(text[0] == 0 && text[1] == 0)) text++;
        const unsigned char* after = (text + 1 < end) ? text + 2 : end;
        if (type == 1 && length >= 0x19) {
            const unsigned char* uuid = cursor + 8;
            bool zero = true;
            for (int i = 0; i < 16; i++) {
                if (uuid[i]) {
                    zero = false;
                    break;
                }
            }
            if (zero) return "";
            char out[48];
            // 前三个字段按 SMBIOS 规范是小端
            sprintf_s(out, "%02X%02X%02X%02X-%02X%02X-%02X%02X-%02X%02X-%02X%02X%02X%02X%02X%02X",
                      uuid[3], uuid[2], uuid[1], uuid[0], uuid[5], uuid[4], uuid[7], uuid[6],
                      uuid[8], uuid[9], uuid[10], uuid[11], uuid[12], uuid[13], uuid[14], uuid[15]);
            return out;
        }
        if (type == 127) break;
        cursor = after;
    }
    return "";
}

std::string readMac() {
    ULONG size = 0;
    ULONG flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER;
    if (GetAdaptersAddresses(AF_UNSPEC, flags, nullptr, nullptr, &size) != ERROR_BUFFER_OVERFLOW) {
        return "";
    }
    std::vector<unsigned char> buffer(size + 16);
    auto aligned = (IP_ADAPTER_ADDRESSES*)
            ((((ULONG_PTR) buffer.data()) + 15) & ~(ULONG_PTR) 15);
    if (GetAdaptersAddresses(AF_UNSPEC, flags, nullptr, aligned, &size) != NO_ERROR) {
        return "";
    }
    for (auto* adapter = aligned; adapter; adapter = adapter->Next) {
        if (adapter->IfType == IF_TYPE_SOFTWARE_LOOPBACK) continue;
        if (adapter->PhysicalAddressLength < 6) continue;
        char out[32] = {0};
        UINT count = adapter->PhysicalAddressLength > 8 ? 8 : adapter->PhysicalAddressLength;
        for (UINT i = 0; i < count; i++) {
            sprintf_s(out + i * 2, 3, "%02X", adapter->PhysicalAddress[i]);
        }
        return out;
    }
    return "";
}

std::string readCpu() {
    int regs[4] = {0, 0, 0, 0};
    __cpuid(regs, 0);
    char vendor[13] = {0};
    memcpy(vendor, &regs[1], 4);
    memcpy(vendor + 4, &regs[3], 4);
    memcpy(vendor + 8, &regs[2], 4);
    __cpuid(regs, 1);
    char out[64];
    sprintf_s(out, "%s:%08X", vendor, (unsigned) regs[0]);
    return Sanitize(out);
}

// 物理磁盘 0 的序列号（换机箱 / 换硬盘会变，和 MachineGuid 组合能提高唯一性）
std::string readDiskSerial() {
    HANDLE drive = CreateFileW(WX(lanyu_obf::kW_drive).c_str(), 0,
                               FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr,
                               OPEN_EXISTING, 0, nullptr);
    if (drive == INVALID_HANDLE_VALUE) return "";
    STORAGE_PROPERTY_QUERY query{};
    query.PropertyId = StorageDeviceProperty;
    query.QueryType = PropertyStandardQuery;
    std::vector<unsigned char> buffer(1024);
    DWORD returned = 0;
    std::string serial;
    if (DeviceIoControl(drive, IOCTL_STORAGE_QUERY_PROPERTY, &query, sizeof(query),
                        buffer.data(), (DWORD) buffer.size(), &returned, nullptr)) {
        auto* descriptor = (STORAGE_DEVICE_DESCRIPTOR*) buffer.data();
        DWORD offset = descriptor->SerialNumberOffset;
        if (offset != 0 && offset < returned) {
            serial = (const char*) buffer.data() + offset;
        }
    }
    CloseHandle(drive);
    // 去掉首尾空白
    while (!serial.empty() && (serial.front() == ' ' || serial.front() == '\t')) {
        serial.erase(serial.begin());
    }
    while (!serial.empty() && (serial.back() == ' ' || serial.back() == '\t')) {
        serial.pop_back();
    }
    return Sanitize(serial);
}

// ----------------------------------------------------------------------
// 签名（lx3）：HMAC 密钥只存在于 DLL，Java 侧拿不到密钥本身
// ----------------------------------------------------------------------

typedef unsigned int u32;

const u32 K256[64] = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2};

inline u32 Rotr(u32 value, int bits) {
    return (value >> bits) | (value << (32 - bits));
}

void ShaBlock(u32 state[8], const unsigned char* data) {
    u32 w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((u32) data[i * 4] << 24) | ((u32) data[i * 4 + 1] << 16)
               | ((u32) data[i * 4 + 2] << 8) | (u32) data[i * 4 + 3];
    }
    for (int i = 16; i < 64; i++) {
        u32 s0 = Rotr(w[i - 15], 7) ^ Rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
        u32 s1 = Rotr(w[i - 2], 17) ^ Rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    u32 a = state[0], b = state[1], c = state[2], d = state[3];
    u32 e = state[4], f = state[5], g = state[6], h = state[7];
    for (int i = 0; i < 64; i++) {
        u32 s1 = Rotr(e, 6) ^ Rotr(e, 11) ^ Rotr(e, 25);
        u32 ch = (e & f) ^ (~e & g);
        u32 t1 = h + s1 + ch + K256[i] + w[i];
        u32 s0 = Rotr(a, 2) ^ Rotr(a, 13) ^ Rotr(a, 22);
        u32 maj = (a & b) ^ (a & c) ^ (b & c);
        u32 t2 = s0 + maj;
        h = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }
    state[0] += a;
    state[1] += b;
    state[2] += c;
    state[3] += d;
    state[4] += e;
    state[5] += f;
    state[6] += g;
    state[7] += h;
}

struct Sha256Ctx {
    u32 state[8];
    unsigned char block[64];
    size_t used;
    unsigned long long total;
};

void ShaInit(Sha256Ctx& ctx) {
    ctx.state[0] = 0x6a09e667;
    ctx.state[1] = 0xbb67ae85;
    ctx.state[2] = 0x3c6ef372;
    ctx.state[3] = 0xa54ff53a;
    ctx.state[4] = 0x510e527f;
    ctx.state[5] = 0x9b05688c;
    ctx.state[6] = 0x1f83d9ab;
    ctx.state[7] = 0x5be0cd19;
    ctx.used = 0;
    ctx.total = 0;
}

void ShaUpdate(Sha256Ctx& ctx, const void* data, size_t size) {
    const unsigned char* cursor = (const unsigned char*) data;
    ctx.total += size;
    while (size > 0) {
        size_t take = 64 - ctx.used;
        if (take > size) take = size;
        memcpy(ctx.block + ctx.used, cursor, take);
        ctx.used += take;
        cursor += take;
        size -= take;
        if (ctx.used == 64) {
            ShaBlock(ctx.state, ctx.block);
            ctx.used = 0;
        }
    }
}

void ShaFinish(Sha256Ctx& ctx, unsigned char out[32]) {
    unsigned long long bits = ctx.total * 8;
    unsigned char marker = 0x80;
    ShaUpdate(ctx, &marker, 1);
    unsigned char zero = 0;
    while (ctx.used != 56) ShaUpdate(ctx, &zero, 1);
    unsigned char length[8];
    for (int i = 0; i < 8; i++) length[i] = (unsigned char) (bits >> (56 - i * 8));
    ShaUpdate(ctx, length, 8);
    for (int i = 0; i < 8; i++) {
        out[i * 4] = (unsigned char) (ctx.state[i] >> 24);
        out[i * 4 + 1] = (unsigned char) (ctx.state[i] >> 16);
        out[i * 4 + 2] = (unsigned char) (ctx.state[i] >> 8);
        out[i * 4 + 3] = (unsigned char) ctx.state[i];
    }
}

void HmacSha256(const unsigned char* key, size_t keyLength, const std::string& message,
                unsigned char out[32]) {
    unsigned char trimmed[64] = {0};
    if (keyLength > 64) {
        Sha256Ctx ctx;
        ShaInit(ctx);
        ShaUpdate(ctx, key, keyLength);
        unsigned char digest[32];
        ShaFinish(ctx, digest);
        memcpy(trimmed, digest, 32);
    } else if (keyLength > 0) {
        memcpy(trimmed, key, keyLength);
    }
    unsigned char inner[64];
    unsigned char outer[64];
    for (int i = 0; i < 64; i++) {
        inner[i] = (unsigned char) (trimmed[i] ^ 0x36);
        outer[i] = (unsigned char) (trimmed[i] ^ 0x5C);
    }
    Sha256Ctx ctx;
    ShaInit(ctx);
    ShaUpdate(ctx, inner, 64);
    ShaUpdate(ctx, message.data(), message.size());
    unsigned char digest[32];
    ShaFinish(ctx, digest);
    ShaInit(ctx);
    ShaUpdate(ctx, outer, 64);
    ShaUpdate(ctx, digest, 32);
    ShaFinish(ctx, out);
    memset(trimmed, 0, sizeof(trimmed));
}

// 密钥按 4 字节一组拆分存放：K = ((A * B + C) & 0xFF) ^ D
// 表由构建期脚本 native/build/gen_auth_key.py 根据 keys/auth.key 生成。
#include "build/auth_key.h"

void DeriveKey(unsigned char key[32]) {
    for (int i = 0; i < 32; i++) {
        unsigned int a = lanyu_key::KEY_ENC[i * 4];
        unsigned int b = lanyu_key::KEY_ENC[i * 4 + 1];
        unsigned int c = lanyu_key::KEY_ENC[i * 4 + 2];
        unsigned int d = lanyu_key::KEY_ENC[i * 4 + 3];
        key[i] = (unsigned char) ((((a * b) + c) & 0xFF) ^ d);
    }
}

void Wipe(void* data, size_t size) {
    volatile unsigned char* cursor = (volatile unsigned char*) data;
    while (size--) *cursor++ = 0;
}

const char HEX_DIGITS[] = "0123456789abcdef";

void ToHex(const unsigned char* data, size_t size, char* out) {
    for (size_t i = 0; i < size; i++) {
        out[i * 2] = HEX_DIGITS[data[i] >> 4];
        out[i * 2 + 1] = HEX_DIGITS[data[i] & 0x0F];
    }
    out[size * 2] = '\0';
}

// 与 Java 侧 HwidCollector.sha256 完全一致：sha256(文本) 的小写 hex 前 32 位
std::string Sha256Hex32(const std::string& text) {
    Sha256Ctx ctx;
    ShaInit(ctx);
    ShaUpdate(ctx, text.data(), text.size());
    unsigned char digest[32];
    ShaFinish(ctx, digest);
    char hex[65];
    ToHex(digest, 32, hex);
    return std::string(hex, 32);
}

std::string TrimValue(std::string value) {
    while (!value.empty() && (value.back() == ' ' || value.back() == '\t')) value.pop_back();
    while (!value.empty() && (value.front() == ' ' || value.front() == '\t')) value.erase(value.begin());
    return value;
}

/**
 * 与 Java 侧一致的本机 HWID：sha256(smbios|disk|cpu) 的前 32 位。
 *
 * <p>只用与系统安装无关的硬件级部件：重装系统、改注册表 MachineGuid、重建用户都不会改变。
 * 故意不含 MAC / 卷序列号（换网络、格式化就会变）。
 * 主板 UUID 和磁盘序列号都读不到时不兜底（单独 CPUID 所有同型号机器都一样），返回空串，
 * 由 lx3 / lx5 拒绝签名，客户端会被代理按未验证设备限制黑屋。
 */
std::string DeviceHwid() {
    std::string smbios = TrimValue(readSmbiosUuid());
    std::string disk = TrimValue(readDiskSerial());
    std::string cpu = TrimValue(readCpu());
    if (smbios.empty() && disk.empty()) {
        return "";
    }
    return Sha256Hex32(smbios + "|" + disk + "|" + cpu);
}

bool EqualsNoCase(const std::string& left, const std::string& right) {
    if (left.size() != right.size()) return false;
    for (size_t i = 0; i < left.size(); i++) {
        char a = left[i];
        char b = right[i];
        if (a >= 'A' && a <= 'Z') a = (char) (a + 32);
        if (b >= 'A' && b <= 'Z') b = (char) (b + 32);
        if (a != b) return false;
    }
    return true;
}

int finish(Writer& writer, char* out) {
    if (!writer.buffer.empty()) {
        memcpy(out, writer.buffer.data(), writer.buffer.size());
    }
    return (int) writer.buffer.size();
}

// ----------------------------------------------------------------------
// 反 Dump / 深度反调试 / 代码段自校验
// ----------------------------------------------------------------------

/** 已调用过的导出位图：四个导出都被用过一次后，JNA 已经缓存了函数指针，才能安全抹掉 PE 头 */
volatile LONG g_usedExports = 0;
bool g_headersWiped = false;
bool g_textReady = false;
ULONG_PTR g_textStart = 0;
SIZE_T g_textSize = 0;
unsigned int g_textHash = 0;

ULONG_PTR SelfBase() {
    HMODULE module = nullptr;
    if (!GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS
                            | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
                            (LPCWSTR) &SelfBase, &module)) {
        return 0;
    }
    return (ULONG_PTR) module;
}

unsigned int HashBytes(const unsigned char* data, SIZE_T size) {
    unsigned int hash = 2166136261u;
    for (SIZE_T i = 0; i < size; i++) {
        hash ^= data[i];
        hash *= 16777619u;
    }
    return hash;
}

/** 记录 .text 的基址与初始哈希（必须在抹 PE 头之前调用） */
void InitIntegrity() {
    ULONG_PTR base = SelfBase();
    if (!base) return;
    auto* dos = (const IMAGE_DOS_HEADER*) base;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) return;
    auto* nt = (const IMAGE_NT_HEADERS*) (base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE) return;
    auto* section = IMAGE_FIRST_SECTION(nt);
    for (unsigned i = 0; i < nt->FileHeader.NumberOfSections; i++, section++) {
        if (section->Characteristics & IMAGE_SCN_MEM_EXECUTE) {
            g_textStart = base + section->VirtualAddress;
            g_textSize = section->Misc.VirtualSize;
            g_textHash = HashBytes((const unsigned char*) g_textStart, g_textSize);
            g_textReady = true;
            return;
        }
    }
}

/** 运行时代码段是否被改过（打补丁 / inline hook / 调试器写入） */
bool IntegrityBroken() {
    if (!g_textReady || !g_textStart || !g_textSize) return false;
    return HashBytes((const unsigned char*) g_textStart, g_textSize) != g_textHash;
}

/** 让当前线程对调试器不可见（ThreadHideFromDebugger = 0x11） */
void HideFromDebugger() {
    HMODULE ntdll = GetModuleHandleW(WX(lanyu_obf::kW_ntdll).c_str());
    if (!ntdll) return;
    using NtSetInformationThreadFn = LONG(NTAPI*)(HANDLE, ULONG, PVOID, ULONG);
    auto setInfo = (NtSetInformationThreadFn) GetProcAddress(ntdll, SX(lanyu_obf::kS_nsit).c_str());
    if (setInfo) {
        setInfo(GetCurrentThread(), 0x11, nullptr, 0);
    }
}

/** PEB / NtQueryInformationProcess / 硬件断点：比 IsDebuggerPresent 更难绕过 */
bool DeepDebugger() {
    auto* peb = (LanyuPeb*) __readgsqword(0x60);
    if (peb) {
        if (peb->BeingDebugged) return true;
        // x64 PEB->NtGlobalFlag 固定在 +0xBC，调试器会置 FLG_HEAP_* 位
        DWORD globalFlag = *(const DWORD*) ((const unsigned char*) peb + 0xBC);
        if (globalFlag & 0x70) return true;
    }

    HMODULE ntdll = GetModuleHandleW(WX(lanyu_obf::kW_ntdll).c_str());
    if (ntdll) {
        using NtQueryInformationProcessFn = LONG(NTAPI*)(HANDLE, ULONG, PVOID, ULONG, PULONG);
        auto query = (NtQueryInformationProcessFn) GetProcAddress(
                ntdll, SX(lanyu_obf::kS_nqip).c_str());
        if (query) {
            ULONG_PTR port = 0;
            if (query(GetCurrentProcess(), 7, &port, sizeof(port), nullptr) == 0 && port) {
                return true;
            }
            ULONG flags = 1;
            if (query(GetCurrentProcess(), 0x1F, &flags, sizeof(flags), nullptr) == 0
                && flags == 0) {
                return true;
            }
            HANDLE object = nullptr;
            if (query(GetCurrentProcess(), 0x1E, &object, sizeof(object), nullptr) == 0
                && object) {
                return true;
            }
        }
    }

    CONTEXT context{};
    context.ContextFlags = CONTEXT_DEBUG_REGISTERS;
    if (GetThreadContext(GetCurrentThread(), &context)) {
        if (context.Dr0 || context.Dr1 || context.Dr2 || context.Dr3) {
            return true;
        }
    }
    return false;
}

/**
 * 抹掉内存中的 PE 头（DOS 头 / NT 头 / 节表）。
 * 常见 dump 工具依赖这些结构定位 .text、节表和导出目录；抹掉后内存转储拿不到有效 PE。
 * 必须等四个导出都调用过：JNA 已缓存函数指针，再改头不会影响后续调用。
 */
void ErasePeHeaders() {
    if (g_headersWiped) return;
    ULONG_PTR base = SelfBase();
    if (!base) return;
    auto* dos = (const IMAGE_DOS_HEADER*) base;
    if (dos->e_magic != IMAGE_DOS_SIGNATURE) {
        g_headersWiped = true;
        return;
    }
    auto* nt = (const IMAGE_NT_HEADERS*) (base + dos->e_lfanew);
    SIZE_T size = nt->OptionalHeader.SizeOfHeaders;
    if (size < 0x200 || size > 0x10000) return;
    DWORD old = 0;
    if (!VirtualProtect((void*) base, size, PAGE_READWRITE, &old)) return;
    volatile unsigned char* cursor = (volatile unsigned char*) base;
    for (SIZE_T i = 0; i < size; i++) {
        cursor[i] = (unsigned char) (0xCC ^ (i * 131));
    }
    VirtualProtect((void*) base, size, old, &old);
    FlushInstructionCache(GetCurrentProcess(), (void*) base, size);
    g_headersWiped = true;
}

/** 记录一次导出调用；Java 会调用的 5 个导出（lx0/lx2/lx3/lx4/lx5）都到齐后执行反 dump */
void MarkExport(int index) {
    const LONG need = (1L << 0) | (1L << 2) | (1L << 3) | (1L << 4) | (1L << 5);
    LONG mask = InterlockedOr(&g_usedExports, 1L << index);
    if ((mask | (1L << index)) == need) {
        ErasePeHeaders();
    }
}

/** 每个导出入口都会调用：一次性隐藏线程 + 记录代码段初始哈希 */
void HardenRuntime() {
    static volatile LONG once = 0;
    if (InterlockedCompareExchange(&once, 1, 0) == 0) {
        HideFromDebugger();
        InitIntegrity();
    }
}

// ----------------------------------------------------------------------
// 每设备 P-256 密钥（私钥用 DPAPI 加密后保存，Java 侧拿不到）
// ----------------------------------------------------------------------

BCRYPT_ALG_HANDLE g_eccAlg = nullptr;
BCRYPT_KEY_HANDLE g_deviceKey = nullptr;
std::string g_devicePubHex;
bool g_deviceTried = false;

/** device.blob 与本 DLL 同目录（即 <游戏目录>/lanyu/dll/） */
std::string DeviceBlobPath() {
    ULONG_PTR base = SelfBase();
    if (!base) return "";
    char path[MAX_PATH] = {0};
    if (!GetModuleFileNameA((HMODULE) base, path, MAX_PATH)) return "";
    std::string full(path);
    size_t slash = full.find_last_of("\\/");
    if (slash == std::string::npos) return "";
    return full.substr(0, slash + 1) + "device.blob";
}

bool ReadAllBytes(const std::string& path, std::vector<unsigned char>& out) {
    HANDLE file = CreateFileA(path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                              OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    LARGE_INTEGER size{};
    bool ok = GetFileSizeEx(file, &size) && size.QuadPart > 0 && size.QuadPart < 16384;
    if (ok) {
        out.resize((size_t) size.QuadPart);
        DWORD read = 0;
        ok = ReadFile(file, out.data(), (DWORD) out.size(), &read, nullptr) && read == out.size();
        if (!ok) out.clear();
    }
    CloseHandle(file);
    return ok;
}

bool WriteAllBytes(const std::string& path, const unsigned char* data, size_t size) {
    HANDLE file = CreateFileA(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS,
                              FILE_ATTRIBUTE_HIDDEN, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    DWORD written = 0;
    bool ok = WriteFile(file, data, (DWORD) size, &written, nullptr) && written == size;
    CloseHandle(file);
    return ok;
}

/**
 * 载入或生成设备密钥。
 *
 * <p>私钥先导出成 BCRYPT_ECCPRIVATE_BLOB，再用 CryptProtectData 按「当前 Windows 用户 + 本机」
 * 加密写盘；换机器或换用户都解不开，只能重新登记。公钥始终可由私钥导出，用于 lx4。
 */
bool EnsureDeviceKey() {
    if (g_deviceKey) return true;
    if (g_deviceTried) return false;
    g_deviceTried = true;

    if (!BCRYPT_SUCCESS(BCryptOpenAlgorithmProvider(&g_eccAlg, BCRYPT_ECDSA_P256_ALGORITHM,
                                                    nullptr, 0))) {
        g_eccAlg = nullptr;
        return false;
    }

    std::string path = DeviceBlobPath();
    std::vector<unsigned char> stored;
    if (!path.empty() && ReadAllBytes(path, stored)) {
        DATA_BLOB in{(DWORD) stored.size(), stored.data()};
        DATA_BLOB plain{};
        if (CryptUnprotectData(&in, nullptr, nullptr, nullptr, nullptr,
                               CRYPTPROTECT_UI_FORBIDDEN, &plain)) {
            NTSTATUS status = BCryptImportKeyPair(g_eccAlg, nullptr, BCRYPT_ECCPRIVATE_BLOB,
                                                  &g_deviceKey, plain.pbData, plain.cbData, 0);
            SecureZeroMemory(plain.pbData, plain.cbData);
            LocalFree(plain.pbData);
            if (!BCRYPT_SUCCESS(status)) g_deviceKey = nullptr;
        }
    }

    if (!g_deviceKey) {
        if (!BCRYPT_SUCCESS(BCryptGenerateKeyPair(g_eccAlg, &g_deviceKey, 256, 0))) {
            g_deviceKey = nullptr;
            return false;
        }
        if (!BCRYPT_SUCCESS(BCryptFinalizeKeyPair(g_deviceKey, 0))) {
            BCryptDestroyKey(g_deviceKey);
            g_deviceKey = nullptr;
            return false;
        }
        unsigned char blob[512];
        ULONG blobLen = 0;
        if (BCRYPT_SUCCESS(BCryptExportKey(g_deviceKey, nullptr, BCRYPT_ECCPRIVATE_BLOB,
                                           blob, sizeof(blob), &blobLen, 0))
            && !path.empty()) {
            DATA_BLOB in{blobLen, blob};
            DATA_BLOB sealed{};
            if (CryptProtectData(&in, L"lanyu-device", nullptr, nullptr, nullptr,
                                 CRYPTPROTECT_UI_FORBIDDEN, &sealed)) {
                WriteAllBytes(path, sealed.pbData, sealed.cbData);
                LocalFree(sealed.pbData);
            }
        }
        SecureZeroMemory(blob, sizeof(blob));
    }

    unsigned char pub[128];
    ULONG pubLen = 0;
    if (!BCRYPT_SUCCESS(BCryptExportKey(g_deviceKey, nullptr, BCRYPT_ECCPUBLIC_BLOB,
                                        pub, sizeof(pub), &pubLen, 0))) {
        return false;
    }
    // BCRYPT_ECCKEY_BLOB 头 8 字节（magic + cbKey），后面是 X||Y 各 32 字节
    if (pubLen != 8 + 64) {
        return false;
    }
    char hex[129];
    ToHex(pub + 8, 64, hex);
    g_devicePubHex.assign(hex, 128);
    return true;
}

} // namespace

// 导出名故意无意义，避免被按符号名定位
extern "C" __declspec(dllexport) int lx0(char* out, int outSize) {
    if (!out || outSize <= 0) return 0;
    HardenRuntime();
    Writer writer{"", outSize};
    writer.emit(SX(lanyu_obf::kS_ver));
    collectModules(writer);
    collectProcesses(writer);
    collectHooks(writer);
    collectDebugger(writer);
    collectThreads(writer);
    // 隐藏映像 / 加载器链 / IAT 校验：能覆盖反射注入、手工映射、摘链和导入表改写
    std::vector<std::pair<ULONG_PTR, ULONG_PTR>> ranges;
    collectModuleRanges(ranges);
    collectHiddenImages(ranges, writer);
    collectLoaderIntegrity(writer);
    collectIatHooks(writer);
    // 代码段自校验：发现内存补丁 / inline hook 后修改的字节
    if (IntegrityBroken()) {
        writer.emit(SX(lanyu_obf::kS_tamper));
    }
    int result = finish(writer, out);
    MarkExport(0);
    return result;
}

extern "C" __declspec(dllexport) int lx1() {
    HardenRuntime();
    MarkExport(1);
    return 7;
}

// 签名：用 DLL 内置密钥算 HMAC-SHA256(nonce|hwid|version)，返回 64 位小写 hex。
//
// 签名前先用 native 自己采集的硬件部件重算一遍 hwid：
// 与 Java 侧一致（MachineGuid|卷序列号|主板 UUID|CPUID|磁盘序列号 的 sha256 前 32 位），
// 对不上说明报文里的 hwid 不是本机算出来的（改包 / 伪装程序伪造），直接拒绝签名。
// 硬件部件全都读不到时不做兜底：直接拒绝签名，由代理按未验证设备限制黑屋。
extern "C" __declspec(dllexport) int lx3(const char* nonce, const char* hwid,
                                         const char* version, char* out, int outSize) {
    if (!nonce || !hwid || !version || !out || outSize < 65) return 0;
    HardenRuntime();
    // 用自己采集的硬件部件重算 HWID 复核：改包 / 伪装程序伪造的 HWID 对不上，直接拒绝签名；
    // 硬件部件读不到（empty）同样拒绝，避免"删 DLL / 精简系统"换个 HWID 继续进服
    std::string expected = DeviceHwid();
    if (expected.empty() || !EqualsNoCase(expected, hwid)) return 0;
    unsigned char key[32];
    DeriveKey(key);
    std::string message = std::string(nonce) + "|" + hwid + "|" + version;
    unsigned char mac[32];
    HmacSha256(key, sizeof(key), message, mac);
    Wipe(key, sizeof(key));
    char hex[65];
    ToHex(mac, sizeof(mac), hex);
    memcpy(out, hex, 65);
    MarkExport(3);
    return 64;
}

// 设备公钥：返回 X||Y 各 32 字节的 128 位小写 hex。首次调用会生成密钥并落盘。
extern "C" __declspec(dllexport) int lx4(char* out, int outSize) {
    if (!out || outSize < 128) return 0;
    HardenRuntime();
    if (!EnsureDeviceKey()) return 0;
    memcpy(out, g_devicePubHex.data(), 128);
    MarkExport(4);
    return 128;
}

// 设备签名：用本机设备私钥对 sha256(nonce|hwid|version) 做 ECDSA P-256，返回 r||s 128 位小写 hex。
// 与 lx3 一样先用硬件部件重算 HWID 复核，改包伪造的 HWID 直接拒绝。
extern "C" __declspec(dllexport) int lx5(const char* nonce, const char* hwid,
                                         const char* version, char* out, int outSize) {
    if (!nonce || !hwid || !version || !out || outSize < 129) return 0;
    HardenRuntime();
    // 与 lx3 一致：用自己采集的硬件部件重算 HWID，对不上（或读不到）直接拒绝签名
    std::string expected = DeviceHwid();
    if (expected.empty() || !EqualsNoCase(expected, hwid)) return 0;
    if (!EnsureDeviceKey()) return 0;

    std::string message = std::string(nonce) + "|" + hwid + "|" + version;
    Sha256Ctx ctx;
    ShaInit(ctx);
    ShaUpdate(ctx, message.data(), message.size());
    unsigned char digest[32];
    ShaFinish(ctx, digest);

    unsigned char sig[64];
    ULONG sigLen = 0;
    if (!BCRYPT_SUCCESS(BCryptSignHash(g_deviceKey, nullptr, digest, sizeof(digest),
                                       sig, sizeof(sig), &sigLen, 0))
        || sigLen != sizeof(sig)) {
        return 0;
    }
    char hex[129];
    ToHex(sig, sizeof(sig), hex);
    memcpy(out, hex, 129);
    MarkExport(5);
    return 128;
}

// 设备码部件：JVM 侧会用自己的结果和这里的 GUID 交叉比对
extern "C" __declspec(dllexport) int lx2(char* out, int outSize) {
    if (!out || outSize <= 0) return 0;
    HardenRuntime();
    Writer writer{"", outSize};
    writer.emit(SX(lanyu_obf::kS_ver));

    std::string guid = readMachineGuid();
    if (guid.empty()) {
        writer.emit(SX(lanyu_obf::kS_hwidFail));
    } else {
        writer.emit(SX(lanyu_obf::kS_guid) + guid);
    }
    std::string volume = readVolumeSerial();
    if (!volume.empty()) writer.emit(SX(lanyu_obf::kS_vol) + volume);
    std::string smbios = readSmbiosUuid();
    if (!smbios.empty()) writer.emit(SX(lanyu_obf::kS_smbios) + smbios);
    std::string mac = readMac();
    if (!mac.empty()) writer.emit(SX(lanyu_obf::kS_mac) + mac);
    std::string cpu = readCpu();
    if (!cpu.empty()) writer.emit(SX(lanyu_obf::kS_cpu) + cpu);
    std::string disk = readDiskSerial();
    if (!disk.empty()) writer.emit(SX(lanyu_obf::kS_disk) + disk);

    int result = finish(writer, out);
    MarkExport(2);
    return result;
}
