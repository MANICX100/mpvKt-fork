const std = @import("std");
const builtin = @import("builtin");
const linux = std.os.linux;
const jni = @cImport(@cInclude("jni.h"));

const JNIEnv = jni.JNIEnv;
const jclass = jni.jclass;
const jstring = jni.jstring;
const jlongArray = jni.jlongArray;
const jint = jni.jint;
const jlong = jni.jlong;
const jboolean = jni.jboolean;

// ADPF C function pointer types (Android API 33+, dynamically loaded from libandroid.so)
const APerformanceHintManager = opaque {};
const APerformanceHintSession = opaque {};
const FnGetManager = *const fn () callconv(.c) ?*APerformanceHintManager;
const FnCreateSession = *const fn (*APerformanceHintManager, [*]const i32, usize, i64) callconv(.c) ?*APerformanceHintSession;
const FnUpdateTarget = *const fn (*APerformanceHintSession, i64) callconv(.c) i32;
const FnReportActual = *const fn (*APerformanceHintSession, i64) callconv(.c) i32;
const FnCloseSession = *const fn (*APerformanceHintSession) callconv(.c) void;

extern "c" fn dlopen(filename: ?[*:0]const u8, flags: c_int) ?*anyopaque;
extern "c" fn dlsym(handle: ?*anyopaque, symbol: [*:0]const u8) ?*anyopaque;

const RTLD_LAZY: c_int = 1;
const PR_SET_TIMERSLACK: usize = 29;
const PRIO_PROCESS: i32 = 0;

var adpf_init_done: std.atomic.Value(u8) = std.atomic.Value(u8).init(0);
var fn_get_manager: ?FnGetManager = null;
var fn_create_session: ?FnCreateSession = null;
var fn_update_target: ?FnUpdateTarget = null;
var fn_report_actual: ?FnReportActual = null;
var fn_close_session: ?FnCloseSession = null;

fn initAdpf() void {
    if (adpf_init_done.load(.acquire) != 0) return;
    if (dlopen("libandroid.so", RTLD_LAZY)) |handle| {
        if (dlsym(handle, "APerformanceHint_getManager")) |p| fn_get_manager = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_createSession")) |p| fn_create_session = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_updateTargetWorkDuration")) |p| fn_update_target = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_reportActualWorkDuration")) |p| fn_report_actual = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_closeSession")) |p| fn_close_session = @ptrCast(@alignCast(p));
    }
    adpf_init_done.store(1, .release);
}

fn readSmallFile(path: [*:0]const u8, buf: []u8) ?[]const u8 {
    const fd_rc = linux.openat(linux.AT.FDCWD, path, .{ .ACCMODE = .RDONLY }, 0);
    if (@as(isize, @bitCast(fd_rc)) < 0) return null;
    const fd: i32 = @intCast(fd_rc);
    defer _ = linux.close(fd);
    const n_rc = linux.read(fd, buf.ptr, buf.len);
    if (@as(isize, @bitCast(n_rc)) <= 0) return null;
    return buf[0..n_rc];
}

fn parseU64Ascii(s: []const u8) u64 {
    var val: u64 = 0;
    for (s) |ch| {
        if (ch >= '0' and ch <= '9') {
            val = val * 10 + (ch - '0');
        } else if (val > 0) {
            break;
        }
    }
    return val;
}

fn probeTotalRamMiB() i64 {
    // Parse MemTotal from /proc/meminfo (works cleanly across 32-bit and 64-bit Android ABIs)
    var buf: [512]u8 = undefined;
    const data = readSmallFile("/proc/meminfo", &buf) orelse return 4096;
    if (std.mem.indexOf(u8, data, "MemTotal:")) |idx| {
        const kb = parseU64Ascii(data[idx + 9 ..]);
        if (kb > 0) return @intCast(kb / 1024);
    }
    return 4096;
}

fn probeCpuTopology() struct { total: i64, perf: i64 } {
    var freqs: [64]u64 = [_]u64{0} ** 64;
    var total: usize = 0;
    var max_freq: u64 = 0;
    var min_freq: u64 = std.math.maxInt(u64);
    var path_buf: [96]u8 = undefined;
    var val_buf: [64]u8 = undefined;

    for (0..64) |cpu| {
        const slice = std.fmt.bufPrintZ(&path_buf, "/sys/devices/system/cpu/cpu{d}/cpufreq/cpuinfo_max_freq", .{cpu}) catch break;
        const text = readSmallFile(slice.ptr, &val_buf) orelse {
            // Check if CPU exists at all via online/present fallback
            const dir_slice = std.fmt.bufPrintZ(&path_buf, "/sys/devices/system/cpu/cpu{d}", .{cpu}) catch break;
            const rc = linux.faccessat(linux.AT.FDCWD, dir_slice.ptr, 0, 0);
            if (@as(isize, @bitCast(rc)) < 0) break;
            total += 1;
            continue;
        };
        const freq = parseU64Ascii(text);
        freqs[cpu] = freq;
        total += 1;
        if (freq > max_freq) max_freq = freq;
        if (freq > 0 and freq < min_freq) min_freq = freq;
    }

    if (total == 0) return .{ .total = 4, .perf = 4 };
    if (max_freq == 0 or max_freq == min_freq) {
        return .{ .total = @intCast(total), .perf = @intCast(total) };
    }

    // Performance/big cores: cores with max_freq >= 75% of peak SoC frequency
    const threshold = (max_freq * 3) / 4;
    var perf: usize = 0;
    for (0..total) |cpu| {
        if (freqs[cpu] >= threshold) perf += 1;
    }
    if (perf == 0) perf = total;
    return .{ .total = @intCast(total), .perf = @intCast(perf) };
}

fn probeSimdCaps() i64 {
    // Parse /proc/self/auxv for AT_HWCAP (16) and AT_HWCAP2 (26)
    var buf: [1024]u8 = undefined;
    const data = readSmallFile("/proc/self/auxv", &buf) orelse return 0;
    const Word = usize;
    const entry_size = @sizeOf(Word) * 2;
    var hwcap: u64 = 0;
    var hwcap2: u64 = 0;
    var off: usize = 0;
    while (off + entry_size <= data.len) : (off += entry_size) {
        const tag = std.mem.readInt(Word, data[off..][0..@sizeOf(Word)], .little);
        const val = std.mem.readInt(Word, data[off + @sizeOf(Word) ..][0..@sizeOf(Word)], .little);
        if (tag == 0) break;
        if (tag == 16) hwcap = val;
        if (tag == 26) hwcap2 = val;
    }
    var flags: i64 = 0;
    if (builtin.cpu.arch == .aarch64) {
        if ((hwcap & (1 << 1)) != 0) flags |= 1 << 0; // ASIMD / NEON
        if ((hwcap & (1 << 20)) != 0) flags |= 1 << 1; // ASIMDDP (dotprod)
        if ((hwcap & (1 << 22)) != 0) flags |= 1 << 2; // SVE
        if ((hwcap2 & (1 << 1)) != 0) flags |= 1 << 3; // SVE2
        if ((hwcap2 & (1 << 13)) != 0) flags |= 1 << 4; // I8MM
    }
    return flags;
}

/// Returns [totalRamMiB, totalCores, perfCores, simdFlags]
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeProbeHardware(
    env: *JNIEnv,
    _: jclass,
) callconv(.c) jlongArray {
    const topo = probeCpuTopology();
    const out = [4]jlong{
        probeTotalRamMiB(),
        topo.total,
        topo.perf,
        probeSimdCaps(),
    };
    const arr = env.*.*.NewLongArray.?(env, 4);
    if (arr != null) {
        env.*.*.SetLongArrayRegion.?(env, arr, 0, 4, &out);
    }
    return arr;
}

/// Applies minimum kernel timer slack (1ns), raises playback process priority,
/// and starts an Android ADPF APerformanceHintSession (API 33+) if available.
/// Returns opaque session handle (0 if ADPF unavailable).
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeBeginPlaybackBoost(
    _: *JNIEnv,
    _: jclass,
    target_frame_ns: jlong,
) callconv(.c) jlong {
    // Eliminate Android's default 50us-40ms timer slack coalescing on frame pacing sleeps
    _ = linux.syscall5(.prctl, PR_SET_TIMERSLACK, 1, 0, 0, 0);
    // Elevate thread/process nice value (best-effort; kernel clamps if unprivileged)
    _ = linux.syscall3(.setpriority, @as(usize, @intCast(PRIO_PROCESS)), 0, @as(usize, @bitCast(@as(isize, -4))));

    initAdpf();
    const get_mgr = fn_get_manager orelse return 0;
    const create_sess = fn_create_session orelse return 0;
    const mgr = get_mgr() orelse return 0;

    const tid: i32 = @intCast(linux.gettid());
    var tids = [1]i32{tid};
    const clamped_target: i64 = if (target_frame_ns > 1_000_000) target_frame_ns else 15_151_515;
    const sess = create_sess(mgr, &tids, 1, clamped_target) orelse return 0;
    return @intCast(@intFromPtr(sess));
}

export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeUpdateTargetDuration(
    _: *JNIEnv,
    _: jclass,
    handle: jlong,
    target_frame_ns: jlong,
) callconv(.c) void {
    if (handle == 0 or target_frame_ns <= 1_000_000) return;
    const update = fn_update_target orelse return;
    const sess: *APerformanceHintSession = @ptrFromInt(@as(usize, @intCast(handle)));
    _ = update(sess, target_frame_ns);
}

export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeReportActualDuration(
    _: *JNIEnv,
    _: jclass,
    handle: jlong,
    actual_frame_ns: jlong,
) callconv(.c) void {
    if (handle == 0 or actual_frame_ns <= 0) return;
    const report = fn_report_actual orelse return;
    const sess: *APerformanceHintSession = @ptrFromInt(@as(usize, @intCast(handle)));
    _ = report(sess, actual_frame_ns);
}

export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeEndPlaybackBoost(
    _: *JNIEnv,
    _: jclass,
    handle: jlong,
) callconv(.c) void {
    if (handle != 0) {
        if (fn_close_session) |close_sess| {
            const sess: *APerformanceHintSession = @ptrFromInt(@as(usize, @intCast(handle)));
            close_sess(sess);
        }
    }
    // Restore default nice value
    _ = linux.syscall3(.setpriority, @as(usize, @intCast(PRIO_PROCESS)), 0, 0);
}

/// Fast zero-allocation resolution of /proc/self/fd/<fd> to real readable filesystem path.
/// Returns null if the FD does not map to a directly readable real file.
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeResolveFdPath(
    env: *JNIEnv,
    _: jclass,
    fd: jint,
) callconv(.c) jstring {
    if (fd < 0) return null;
    var proc_path: [48]u8 = undefined;
    const link_path = std.fmt.bufPrintZ(&proc_path, "/proc/self/fd/{d}", .{fd}) catch return null;

    var real_buf: [4096]u8 = undefined;
    const rc = linux.readlinkat(linux.AT.FDCWD, link_path.ptr, &real_buf, real_buf.len - 1);
    const len_signed: isize = @bitCast(rc);
    if (len_signed <= 0) return null;
    const len: usize = @intCast(len_signed);
    real_buf[len] = 0;

    const resolved = real_buf[0..len];
    if (std.mem.startsWith(u8, resolved, "/proc")) return null;
    if (std.mem.startsWith(u8, resolved, "anon_inode:")) return null;
    if (std.mem.startsWith(u8, resolved, "pipe:")) return null;
    if (std.mem.startsWith(u8, resolved, "socket:")) return null;
    if (std.mem.endsWith(u8, resolved, " (deleted)")) return null;

    // Verify direct read access (R_OK = 4)
    const acc = linux.faccessat(linux.AT.FDCWD, @ptrCast(&real_buf), 4, 0);
    if (@as(isize, @bitCast(acc)) < 0) return null;

    return env.*.*.NewStringUTF.?(env, @ptrCast(&real_buf));
}

/// Branchless ASCII lowercase extension check for fast video folder scanning without JVM String allocations.
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeIsVideoFilename(
    env: *JNIEnv,
    _: jclass,
    jname: jstring,
) callconv(.c) jboolean {
    if (jname == null) return 0;
    const cstr = env.*.*.GetStringUTFChars.?(env, jname, null) orelse return 0;
    defer env.*.*.ReleaseStringUTFChars.?(env, jname, cstr);

    const slice = std.mem.span(cstr);
    const dot = std.mem.lastIndexOfScalar(u8, slice, '.') orelse return 0;
    const ext = slice[dot + 1 ..];
    if (ext.len == 0 or ext.len > 8) return 0;

    var packed_ext: u64 = 0;
    for (ext) |ch| {
        const lower: u8 = if (ch >= 'A' and ch <= 'Z') ch | 0x20 else ch;
        packed_ext = (packed_ext << 8) | lower;
    }

    const match = switch (packed_ext) {
        packExt("mkv"),
        packExt("mp4"),
        packExt("m4v"),
        packExt("mov"),
        packExt("webm"),
        packExt("avi"),
        packExt("ts"),
        packExt("m2ts"),
        packExt("mts"),
        packExt("flv"),
        packExt("wmv"),
        packExt("mpg"),
        packExt("mpeg"),
        packExt("vob"),
        packExt("ogv"),
        packExt("ogm"),
        packExt("3gp"),
        packExt("3g2"),
        packExt("hevc"),
        packExt("h265"),
        packExt("h264"),
        packExt("av1"),
        packExt("264"),
        packExt("265"),
        packExt("rmvb"),
        packExt("rm"),
        packExt("asf"),
        packExt("divx"),
        packExt("mxf"),
        packExt("nut"),
        packExt("y4m"),
        packExt("dv"),
        packExt("trp"),
        packExt("tp"),
        packExt("f4v"),
        packExt("mp2v"),
        packExt("mp4v"),
        packExt("m2v"),
        packExt("m1v"),
        packExt("mpeg2"),
        packExt("mpeg4"),
        packExt("x264"),
        packExt("x265"),
        packExt("xvid"),
        => true,
        else => false,
    };
    return if (match) 1 else 0;
}

fn packExt(comptime s: []const u8) u64 {
    comptime {
        var v: u64 = 0;
        for (s) |c| {
            v = (v << 8) | c;
        }
        return v;
    }
}
