"""Runs a command on a pseudo-terminal and answers yes to the build script's own questions and to
apt's. A licence question is never answered: it ends the run with exit code 3."""
import os
import pty
import re
import sys

YES = re.compile(rb"\[(?:y/N|Y/n)\] ?$")
LICENCE = re.compile(rb"[Aa]ccept\?|licen[sc]es? not accepted")

pid, fd = pty.fork()
if pid == 0:
    os.execvp(sys.argv[1], sys.argv[1:])
tail = b""
while True:
    try:
        data = os.read(fd, 65536)
    except OSError:  # the other side closed
        break
    if not data:
        break
    sys.stdout.buffer.write(data)
    sys.stdout.buffer.flush()
    tail = (tail + data)[-400:]
    if LICENCE.search(tail):
        print("\nStopped: a licence question is the owner's to answer.")
        os.close(fd)
        os.waitpid(pid, 0)
        sys.exit(3)
    if YES.search(tail):
        os.write(fd, b"y\n")
        tail = b""
sys.exit(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]))
