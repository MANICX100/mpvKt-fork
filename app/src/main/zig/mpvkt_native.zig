const std = @import("std");
const builtin = @import("builtin");
const linux = std.os.linux;
const jni = @cImport(@cInclude("jni.h"));

const JNIEnv = jni.JNIEnv;
const jclass = jni.jclass;
const jstring = jni.jstring;
const jlongArray = jni.jlongArray;
const jobjectArray = jni.jobjectArray;
const jint = jni.jint;
const jlong = jni.jlong;

// ADPF C function pointer types (Android API 33+/34+, dynamically loaded from libandroid.so)
const APerformanceHintManager = opaque {};
const APerformanceHintSession = opaque {};
const FnGetManager = *const fn () callconv(.c) ?*APerformanceHintManager;
const FnCreateSession = *const fn (*APerformanceHintManager, [*]const i32, usize, i64) callconv(.c) ?*APerformanceHintSession;
const FnUpdateTarget = *const fn (*APerformanceHintSession, i64) callconv(.c) i32;
const FnReportActual = *const fn (*APerformanceHintSession, i64) callconv(.c) i32;
const FnSetThreads = *const fn (*APerformanceHintSession, [*]const i32, usize) callconv(.c) i32;
const FnCloseSession = *const fn (*APerformanceHintSession) callconv(.c) void;

extern "c" fn dlopen(filename: ?[*:0]const u8, flags: c_int) ?*anyopaque;
extern "c" fn dlsym(handle: ?*anyopaque, symbol: [*:0]const u8) ?*anyopaque;
extern "c" fn posix_fadvise64(fd: c_int, offset: i64, len: i64, advice: c_int) c_int;
extern "c" fn realloc(ptr: ?[*]u8, size: usize) ?[*]u8;
extern "c" fn free(ptr: ?[*]u8) void;

const RTLD_LAZY: c_int = 1;
const PR_SET_TIMERSLACK: usize = 29;
const PRIO_PROCESS: i32 = 0;
const POSIX_FADV_SEQUENTIAL: c_int = 2;
const POSIX_FADV_WILLNEED: c_int = 3;
const DT_UNKNOWN: u8 = 0;
const DT_DIR: u8 = 4;
const DT_LNK: u8 = 10;

var adpf_init_done: std.atomic.Value(u8) = std.atomic.Value(u8).init(0);
var fn_get_manager: ?FnGetManager = null;
var fn_create_session: ?FnCreateSession = null;
var fn_update_target: ?FnUpdateTarget = null;
var fn_report_actual: ?FnReportActual = null;
var fn_set_threads: ?FnSetThreads = null;
var fn_close_session: ?FnCloseSession = null;

fn initAdpf() void {
    if (adpf_init_done.load(.acquire) != 0) return;
    if (dlopen("libandroid.so", RTLD_LAZY)) |handle| {
        if (dlsym(handle, "APerformanceHint_getManager")) |p| fn_get_manager = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_createSession")) |p| fn_create_session = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_updateTargetWorkDuration")) |p| fn_update_target = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_reportActualWorkDuration")) |p| fn_report_actual = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_setThreads")) |p| fn_set_threads = @ptrCast(@alignCast(p));
        if (dlsym(handle, "APerformanceHint_closeSession")) |p| fn_close_session = @ptrCast(@alignCast(p));
    }
    adpf_init_done.store(1, .release);
}

fn readSmallFile(path: [*:0]const u8, buf: []u8) ?[]const u8 {
    const fd_rc = linux.openat(linux.AT.FDCWD, path, .{ .ACCMODE = .RDONLY, .CLOEXEC = true }, 0);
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

/// Formats an unsigned integer into `buf` without pulling in `std.fmt`.
fn writeUsize(buf: []u8, value: usize) usize {
    var tmp: [20]u8 = undefined;
    var n: usize = 0;
    var v = value;
    while (true) {
        tmp[n] = @intCast('0' + (v % 10));
        n += 1;
        v /= 10;
        if (v == 0) break;
    }
    var i: usize = 0;
    while (i < n) : (i += 1) {
        buf[i] = tmp[n - 1 - i];
    }
    return n;
}

fn buildPathWithNum(out: []u8, prefix: []const u8, num: usize, suffix: []const u8) [*:0]const u8 {
    @memcpy(out[0..prefix.len], prefix);
    const nlen = writeUsize(out[prefix.len..], num);
    const pos = prefix.len + nlen;
    @memcpy(out[pos .. pos + suffix.len], suffix);
    out[pos + suffix.len] = 0;
    return @ptrCast(out.ptr);
}

fn probeTotalRamMiB() i64 {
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
    var val_buf: [32]u8 = undefined;

    for (0..64) |cpu| {
        const freq_path = buildPathWithNum(&path_buf, "/sys/devices/system/cpu/cpu", cpu, "/cpufreq/cpuinfo_max_freq");
        const text = readSmallFile(freq_path, &val_buf) orelse {
            const dir_path = buildPathWithNum(&path_buf, "/sys/devices/system/cpu/cpu", cpu, "");
            if (@as(isize, @bitCast(linux.faccessat(linux.AT.FDCWD, dir_path, 0, 0))) < 0) break;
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

    const threshold = (max_freq * 3) / 4;
    var perf: usize = 0;
    for (0..total) |cpu| {
        if (freqs[cpu] >= threshold) perf += 1;
    }
    if (perf == 0) perf = total;
    return .{ .total = @intCast(total), .perf = @intCast(perf) };
}

fn probeSimdCaps() i64 {
    var buf: [1024]u8 = undefined;
    const data = readSmallFile("/proc/self/auxv", &buf) orelse return 0;
    const entry_size = @sizeOf(usize) * 2;
    var hwcap: u64 = 0;
    var hwcap2: u64 = 0;
    var off: usize = 0;
    while (off + entry_size <= data.len) : (off += entry_size) {
        const tag = std.mem.readInt(usize, data[off..][0..@sizeOf(usize)], .little);
        const val = std.mem.readInt(usize, data[off + @sizeOf(usize) ..][0..@sizeOf(usize)], .little);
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

fn isPlaybackThreadName(comm: []const u8) bool {
    return std.mem.startsWith(u8, comm, "mpv") or
        std.mem.startsWith(u8, comm, "RenderThread") or
        std.mem.startsWith(u8, comm, "dec/") or
        std.mem.startsWith(u8, comm, "demux") or
        std.mem.startsWith(u8, comm, "lavc") or
        std.mem.startsWith(u8, comm, "MediaCodec") or
        std.mem.startsWith(u8, comm, "CodecLooper");
}

/// Discovers the main thread + active playback pipeline threads (RenderThread, mpv/*, MediaCodec)
/// via zero-allocation raw `getdents64` over `/proc/self/task`.
fn collectPlaybackTids(out: *[16]i32) usize {
    // Refresh can run on a coroutine worker. Keep the UI thread, not that worker.
    const main_tid: i32 = @intCast(linux.getpid());
    out[0] = main_tid;
    var count: usize = 1;

    const dir_rc = linux.openat(
        linux.AT.FDCWD,
        "/proc/self/task",
        .{ .ACCMODE = .RDONLY, .DIRECTORY = true, .CLOEXEC = true },
        0,
    );
    if (@as(isize, @bitCast(dir_rc)) < 0) return count;
    const dir_fd: i32 = @intCast(dir_rc);
    defer _ = linux.close(dir_fd);

    var dents_buf: [4096]u8 align(@alignOf(linux.dirent64)) = undefined;
    var path_buf: [64]u8 = undefined;
    var comm_buf: [32]u8 = undefined;

    while (count < out.len) {
        const n_rc = linux.getdents64(dir_fd, &dents_buf, dents_buf.len);
        const n_signed: isize = @bitCast(n_rc);
        if (n_signed <= 0) break;
        const n: usize = @intCast(n_signed);

        var pos: usize = 0;
        while (pos < n and count < out.len) {
            const entry: *const linux.dirent64 = @ptrCast(@alignCast(&dents_buf[pos]));
            pos += entry.reclen;
            const name_ptr: [*:0]const u8 = @ptrCast(&entry.name);
            const name = std.mem.span(name_ptr);
            if (name.len == 0 or name[0] < '0' or name[0] > '9') continue;
            const tid_u64 = parseU64Ascii(name);
            if (tid_u64 == 0 or tid_u64 > std.math.maxInt(i32)) continue;
            const tid: i32 = @intCast(tid_u64);
            if (tid == main_tid) continue;

            const comm_path = buildPathWithNum(&path_buf, "/proc/self/task/", @intCast(tid), "/comm");
            const comm = readSmallFile(comm_path, &comm_buf) orelse continue;
            if (isPlaybackThreadName(comm)) {
                out[count] = tid;
                count += 1;
            }
        }
    }
    return count;
}

fn boostThreadPriorities(tids: []const i32) void {
    const nice_val: usize = @bitCast(@as(isize, -4));
    for (tids) |tid| {
        _ = linux.syscall3(.setpriority, @as(usize, @intCast(PRIO_PROCESS)), @as(usize, @intCast(tid)), nice_val);
    }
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

/// Applies minimum kernel timer slack (1ns), raises playback thread priorities,
/// and starts an Android ADPF APerformanceHintSession (API 33+) across UI + RenderThread + mpv threads.
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeBeginPlaybackBoost(
    _: *JNIEnv,
    _: jclass,
    target_frame_ns: jlong,
) callconv(.c) jlong {
    _ = linux.syscall5(.prctl, PR_SET_TIMERSLACK, 1, 0, 0, 0);
    var tids: [16]i32 = undefined;
    const tid_count = collectPlaybackTids(&tids);
    boostThreadPriorities(tids[0..tid_count]);

    initAdpf();
    const get_mgr = fn_get_manager orelse return 0;
    const create_sess = fn_create_session orelse return 0;
    const mgr = get_mgr() orelse return 0;

    const clamped_target: i64 = if (target_frame_ns > 1_000_000) target_frame_ns else 16_666_667;
    const sess = create_sess(mgr, &tids, tid_count, clamped_target) orelse return 0;
    return @intCast(@intFromPtr(sess));
}

/// Re-scans `/proc/self/task` after mpv spawns its vo/demux/vd worker threads and updates
/// thread nice values + ADPF session thread list (API 34+).
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeRefreshBoostThreads(
    _: *JNIEnv,
    _: jclass,
    handle: jlong,
) callconv(.c) void {
    var tids: [16]i32 = undefined;
    const tid_count = collectPlaybackTids(&tids);
    boostThreadPriorities(tids[0..tid_count]);
    if (handle == 0) return;
    const set_threads = fn_set_threads orelse return;
    const sess: *APerformanceHintSession = @ptrFromInt(@as(usize, @intCast(handle)));
    _ = set_threads(sess, &tids, tid_count);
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
    _ = linux.syscall3(.setpriority, @as(usize, @intCast(PRIO_PROCESS)), 0, 0);
}

/// Hints sequential kernel VFS readahead on the open FD and resolves `/proc/self/fd/<fd>`
/// to a directly readable real filesystem path with zero heap allocations.
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeResolveFdPath(
    env: *JNIEnv,
    _: jclass,
    fd: jint,
) callconv(.c) jstring {
    if (fd < 0) return null;
    _ = posix_fadvise64(fd, 0, 0, POSIX_FADV_SEQUENTIAL);
    _ = posix_fadvise64(fd, 0, 0, POSIX_FADV_WILLNEED);

    var proc_path: [48]u8 = undefined;
    const link_path = buildPathWithNum(&proc_path, "/proc/self/fd/", @intCast(fd), "");

    var real_buf: [4096]u8 = undefined;
    const rc = linux.readlinkat(linux.AT.FDCWD, link_path, &real_buf, real_buf.len - 1);
    const len_signed: isize = @bitCast(rc);
    if (len_signed <= 0) return null;
    const len: usize = @intCast(len_signed);
    real_buf[len] = 0;

    const resolved = real_buf[0..len];
    if (std.mem.startsWith(u8, resolved, "/proc") or
        std.mem.startsWith(u8, resolved, "anon_inode:") or
        std.mem.startsWith(u8, resolved, "pipe:") or
        std.mem.startsWith(u8, resolved, "socket:") or
        std.mem.endsWith(u8, resolved, " (deleted)"))
    {
        return null;
    }

    if (@as(isize, @bitCast(linux.faccessat(linux.AT.FDCWD, @ptrCast(&real_buf), 4, 0))) < 0) return null;
    return env.*.*.NewStringUTF.?(env, @ptrCast(&real_buf));
}

const DirEntry = struct {
    off: u32,
    len: u32,
    is_dir: bool,
};

fn asciiLower(c: u8) u8 {
    return if (c >= 'A' and c <= 'Z') c | 0x20 else c;
}

fn dirEntryLessThan(names: [*]const u8, a: DirEntry, b: DirEntry) bool {
    if (a.is_dir != b.is_dir) return a.is_dir;
    const sa = names[a.off + 1 .. a.off + a.len];
    const sb = names[b.off + 1 .. b.off + b.len];
    const min_len = @min(sa.len, sb.len);
    for (0..min_len) |i| {
        const la = asciiLower(sa[i]);
        const lb = asciiLower(sb[i]);
        if (la != lb) return la < lb;
    }
    return sa.len < sb.len;
}

/// Compact iterative introsort-style sort (quicksort with median-of-3 + insertion sort + heap fallback).
fn sortDirEntries(items: []DirEntry, names: [*]const u8) void {
    if (items.len < 2) return;
    // Insertion sort for small slices
    if (items.len <= 24) {
        insertionSortDir(items, names);
        return;
    }
    // Shellsort with Ciura gap sequence: O(N log^2 N) worst-case, ~O(N^1.2) typical, zero recursion, ~300 bytes code!
    const gaps = [_]usize{ 701, 301, 132, 57, 23, 10, 4, 1 };
    for (gaps) |gap| {
        if (gap >= items.len) continue;
        var i: usize = gap;
        while (i < items.len) : (i += 1) {
            const key = items[i];
            var j = i;
            while (j >= gap and dirEntryLessThan(names, key, items[j - gap])) : (j -= gap) {
                items[j] = items[j - gap];
            }
            items[j] = key;
        }
    }
}

fn insertionSortDir(items: []DirEntry, names: [*]const u8) void {
    for (1..items.len) |i| {
        const key = items[i];
        var j = i;
        while (j > 0 and dirEntryLessThan(names, key, items[j - 1])) : (j -= 1) {
            items[j] = items[j - 1];
        }
        items[j] = key;
    }
}

/// Zero-stat Linux `getdents64` directory listing sorted directories-first, case-insensitive.
/// Each returned String is prefixed with `'D'` (directory) or `'F'` (file) followed by the name.
/// Returns null if the directory cannot be opened/read.
export fn Java_live_mehiz_mpvkt_util_NativePerfBridge_nativeListDirectory(
    env: *JNIEnv,
    _: jclass,
    jpath: jstring,
) callconv(.c) jobjectArray {
    if (jpath == null) return null;
    const cpath = env.*.*.GetStringUTFChars.?(env, jpath, null) orelse return null;
    defer env.*.*.ReleaseStringUTFChars.?(env, jpath, cpath);

    const dir_rc = linux.openat(
        linux.AT.FDCWD,
        cpath,
        .{ .ACCMODE = .RDONLY, .DIRECTORY = true, .CLOEXEC = true },
        0,
    );
    if (@as(isize, @bitCast(dir_rc)) < 0) return null;
    const dir_fd: i32 = @intCast(dir_rc);
    defer _ = linux.close(dir_fd);

    var entries_ptr: ?[*]DirEntry = null;
    var entries_len: usize = 0;
    var entries_cap: usize = 0;
    defer if (entries_ptr) |p| free(@ptrCast(p));

    var names_ptr: ?[*]u8 = null;
    var names_len: usize = 0;
    var names_cap: usize = 0;
    defer if (names_ptr) |p| free(p);

    var dents_buf: [16384]u8 align(@alignOf(linux.dirent64)) = undefined;
    while (true) {
        const n_rc = linux.getdents64(dir_fd, &dents_buf, dents_buf.len);
        const n_signed: isize = @bitCast(n_rc);
        if (n_signed < 0) return null;
        if (n_signed == 0) break;
        const n: usize = @intCast(n_signed);

        var pos: usize = 0;
        while (pos < n) {
            const entry: *const linux.dirent64 = @ptrCast(@alignCast(&dents_buf[pos]));
            pos += entry.reclen;
            const name_ptr: [*:0]const u8 = @ptrCast(&entry.name);
            const name = std.mem.span(name_ptr);
            if (name.len == 0) continue;
            if (name[0] == '.' and (name.len == 1 or (name.len == 2 and name[1] == '.'))) continue;

            const is_dir = switch (entry.type) {
                DT_DIR => true,
                DT_UNKNOWN, DT_LNK => blk: {
                    const sub_rc = linux.openat(
                        dir_fd,
                        name_ptr,
                        .{ .ACCMODE = .RDONLY, .DIRECTORY = true, .CLOEXEC = true },
                        0,
                    );
                    const sub_signed: isize = @bitCast(sub_rc);
                    if (sub_signed >= 0) {
                        _ = linux.close(@intCast(sub_signed));
                        break :blk true;
                    }
                    break :blk false;
                },
                else => false,
            };

            const need_names = names_len + name.len + 2;
            if (need_names > names_cap) {
                const new_cap = @max(names_cap * 2, @max(need_names, 4096));
                const np = realloc(names_ptr, new_cap) orelse return null;
                names_ptr = np;
                names_cap = new_cap;
            }
            if (entries_len == entries_cap) {
                const new_cap = @max(entries_cap * 2, 128);
                const ep = realloc(@ptrCast(entries_ptr), new_cap * @sizeOf(DirEntry)) orelse return null;
                entries_ptr = @ptrCast(@alignCast(ep));
                entries_cap = new_cap;
            }

            const off: u32 = @intCast(names_len);
            const dst = names_ptr.?[names_len..];
            dst[0] = if (is_dir) 'D' else 'F';
            @memcpy(dst[1 .. 1 + name.len], name);
            dst[1 + name.len] = 0;
            names_len += name.len + 2;

            entries_ptr.?[entries_len] = .{
                .off = off,
                .len = @intCast(name.len + 1),
                .is_dir = is_dir,
            };
            entries_len += 1;
        }
    }

    if (entries_len > 1) {
        sortDirEntries(entries_ptr.?[0..entries_len], names_ptr.?);
    }

    const str_cls = env.*.*.FindClass.?(env, "java/lang/String") orelse return null;
    defer env.*.*.DeleteLocalRef.?(env, str_cls);

    const arr = env.*.*.NewObjectArray.?(env, @intCast(entries_len), str_cls, null) orelse return null;
    if (entries_len > 0) {
        const items = entries_ptr.?[0..entries_len];
        const names = names_ptr.?;
        for (items, 0..) |e, idx| {
            const ptr: [*:0]const u8 = @ptrCast(&names[e.off]);
            const jstr = env.*.*.NewStringUTF.?(env, ptr) orelse continue;
            env.*.*.SetObjectArrayElement.?(env, arr, @intCast(idx), jstr);
            env.*.*.DeleteLocalRef.?(env, jstr);
        }
    }
    return arr;
}
