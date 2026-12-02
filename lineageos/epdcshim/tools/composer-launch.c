/* composer-launch: start the vendor composer in its own SELinux domain with the e-ink shim preloaded.
 * Static, so the system linker namespace never applies to it. For testing on a GSI without
 * changing the boot image. Run as root from a context allowed to transition (Magisk).
 */
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <grp.h>

int main(void) {
    const char *ctx = "u:r:hal_graphics_composer_default:s0";
    int fd = open("/proc/self/attr/exec", O_WRONLY);
    if (fd < 0 || write(fd, ctx, strlen(ctx)) < 0) { perror("setexeccon"); return 1; }
    close(fd);
    gid_t groups[] = { 1003 /* graphics */, 1026 /* drmrpc */ };
    if (setgroups(2, groups) || setgid(1000) || setuid(1000)) { perror("drop to system"); return 1; }
    char *argv[] = { "/vendor/bin/hw/vendor.qti.hardware.display.composer-service", NULL };
    char *envp[] = { "LD_PRELOAD=/vendor/lib64/libbooxepdc.so", "PATH=/vendor/bin:/system/bin", NULL };
    execve(argv[0], argv, envp);
    perror("execve");
    return 1;
}
