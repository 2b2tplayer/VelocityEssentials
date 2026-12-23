# 生成 obf_strings.h：把 DLL 里的特征字符串整理成字节表。
# 公开版不做字符串混淆：这里直接输出明文，运行时直接拷贝使用。
# 用法：python gen_strings.py           （在 native 目录下执行，覆盖 obf_strings.h）
import io
import os

# ASCII 字符串（unsigned char）
A = {
    "kS_modFail": "FLAG|MODULE_ENUM_FAILED",
    "kS_mem": "FLAG|MEMORY_MODULE",
    "kS_mod": "MOD|",
    "kS_phantom": "FLAG|PHANTOM_MODULE",
    "kS_procFail": "FLAG|PROCESS_ENUM_FAILED",
    "kS_proc": "PROC|",
    "kS_jmp32": "jmp_rel32",
    "kS_jmp8": "jmp_short",
    "kS_jmpQ": "jmp_qword",
    "kS_jmpRax": "jmp_rax",
    "kS_ak": "GetAsyncKeyState",
    "kS_ks": "GetKeyState",
    "kS_kbs": "GetKeyboardState",
    "kS_rpm": "ReadProcessMemory",
    "kS_nrvm": "NtReadVirtualMemory",
    "kS_nqsi": "NtQuerySystemInformation",
    "kS_qpc": "QueryPerformanceCounter",
    # 设备码相关 API：被 inline hook / 改写 IAT = 设备码伪装
    "kS_regGetValue": "RegGetValueW",
    "kS_getVolumeInfo": "GetVolumeInformationW",
    "kS_deviceIo": "DeviceIoControl",
    "kS_firmwareTable": "GetSystemFirmwareTable",
    "kS_adapters": "GetAdaptersAddresses",
    "kS_hwidApi": "FLAG|HWID_API_HOOK",
    "kS_hook": "HOOK|",
    "kS_ver": "VER|3",
    # 隐藏映像 / 加载器链 / IAT
    "kS_image": "IMAGE|",
    "kS_iat": "IAT|",
    "kS_unlinked": "FLAG|PEB_UNLINKED",
    # 设备码采集
    "kS_guid": "GUID|",
    "kS_vol": "VOL|",
    "kS_smbios": "SMBIOS|",
    "kS_mac": "MAC|",
    "kS_cpu": "CPU|",
    "kS_disk": "DISK|",
    "kS_hwidFail": "FLAG|HWID_READ_FAILED",
    # 运行时检测
    "kS_thread": "THREAD|",
    "kS_dbg": "FLAG|DEBUGGER",
    "kS_nqit": "NtQueryInformationThread",
    # 反调试 / 反篡改加固
    "kS_nqip": "NtQueryInformationProcess",
    "kS_nsit": "NtSetInformationThread",
    "kS_tamper": "FLAG|TAMPER",
}

# 宽字符串（unsigned short）
W = {
    "kW_user32": "user32.dll",
    "kW_kernel32": "kernel32.dll",
    "kW_ntdll": "ntdll.dll",
    "kW_advapi32": "advapi32.dll",
    "kW_iphlpapi": "iphlpapi.dll",
    "kW_crypto": "SOFTWARE\\Microsoft\\Cryptography",
    "kW_machineguid": "MachineGuid",
    "kW_drive": "\\\\.\\PhysicalDrive0",
}

OUT = []


def plain(src, wide):
    data = [ord(c) for c in src]
    if wide:
        body = ", ".join("0x%04X" % v for v in data) + ", 0x0000"
    else:
        body = ", ".join("0x%02X" % v for v in data) + ", 0x00"
    return body


with io.open("obf_strings.h", "w", encoding="utf-8", newline="\r\n") as f:
    f.write("// 自动生成的字符串表（公开版不做混淆，直接存明文；勿手改）\n")
    f.write("#pragma once\nnamespace lanyu_obf {\n")
    for name, text in A.items():
        f.write("static const unsigned char %s[] = { %s };\n" % (name, plain(text, False)))
    for name, text in W.items():
        f.write("static const unsigned short %s[] = { %s };\n" % (name, plain(text, True)))
    f.write("}\n")

print("obf_strings.h 已生成（明文）：" + os.path.abspath("obf_strings.h"))
