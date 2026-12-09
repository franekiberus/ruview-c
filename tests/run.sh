#!/bin/sh
# Host tests: frame serializer, form parser, app-side frame parser.
set -eu
cd "$(dirname "$0")/.."
out=$(mktemp -d)
gcc -std=c11 -Wall -Wextra -Werror -fsanitize=address,undefined -Ifirmware/main \
    tests/host_test.c firmware/main/rv_frame.c firmware/main/rv_form.c -o "$out/t"
"$out/t" "$out/frame.bin"
javac -d "$out" android/app/src/main/java/pl/ruview/c3/RvFrame.java android/app/src/main/java/pl/ruview/c3/MotionEstimator.java tests/ParserTest.java tests/MotionTest.java
java -cp "$out" ParserTest "$out/frame.bin"
java -cp "$out" MotionTest
rm -rf "$out"
