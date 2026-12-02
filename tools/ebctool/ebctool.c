// ebctool: query and set Boox /dev/ebc settings on a rooted Palma 1 (Boox 4.0.2).
// Only an allowlist of commands is accepted. Each takes or returns a single int.
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

struct cmd { const char *name; unsigned long nr; int is_set; int allowed[4]; int nallowed; const char *help; };
static const struct cmd cmds[] = {
  { "scheme",       0x7006, 1, {2, 4}, 2, "update scheme: 2 = normal, 4 = A2/speed (only these two)" },
  { "speed",        0x7024, 1, {0, 1, 2}, 3, "A2 speed level: 0 Balanced, 1 Fast, 2 Ultrafast (use with scheme 4)" },
  { "regal",        0x700a, 1, {0, 1}, 2, "REAGL enable 0/1" },
  { "regal-supported", 0x7009, 0, {0}, 0, "read: REAGL capability" },
  { "debounce",     0x7310, 0, {0}, 0, "read: TCON debounce parameter" },
};
static const struct cmd *find(const char *n) {
  for (size_t i = 0; i < sizeof cmds / sizeof *cmds; i++) if (!strcmp(cmds[i].name, n)) return &cmds[i];
  return NULL;
}
static void usage(void) {
  fprintf(stderr, "usage: ebctool get <name> | ebctool set <name> <value>\n");
  for (size_t i = 0; i < sizeof cmds / sizeof *cmds; i++)
    fprintf(stderr, "  %-16s 0x%lx %s  %s\n", cmds[i].name, cmds[i].nr, cmds[i].is_set ? "set" : "get", cmds[i].help);
  exit(2);
}
int main(int argc, char **argv) {
  if (argc < 3) usage();
  const struct cmd *c = find(argv[2]);
  if (!c) usage();
  int set = !strcmp(argv[1], "set");
  if (set != c->is_set || (set && argc != 4) || (!set && strcmp(argv[1], "get"))) usage();
  int val = 0;
  if (set) {
    char *end; long v = strtol(argv[3], &end, 0);
    int ok = 0;
    for (int i = 0; i < c->nallowed; i++) if (!*end && v == c->allowed[i]) ok = 1;
    if (!ok) { fprintf(stderr, "value not allowed for %s\n", c->name); return 2; }
    val = (int)v;
  }
  int fd = open("/dev/ebc", O_RDWR);
  if (fd < 0) { perror("open /dev/ebc"); return 1; }
  int before = val;
  int r = ioctl(fd, c->nr, &val);
  if (r < 0) { perror("ioctl"); close(fd); return 1; }
  if (set) printf("%s (0x%lx) set %d -> ret %d\n", c->name, c->nr, before, r);
  else printf("%s (0x%lx) = %d (ret %d)\n", c->name, c->nr, val, r);
  close(fd);
  return 0;
}
