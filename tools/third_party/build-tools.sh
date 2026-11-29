#!/usr/bin/env bash
# Download and build the J2 project's EDA / cross toolchain into the repository.
#
#   tools/third_party/downloads/   source tarballs (cached)
#   tools/third_party/build/       build trees
#   tools/local/                   install prefix (PATH: see tools/env.sh)
#
# No root needed. Host requirements: gcc/g++, make, autoconf, m4, perl,
# python3, tcl-dev, libreadline-dev, libffi-dev, zlib1g-dev, curl, wget.
#
# Usage: tools/third_party/build-tools.sh [component...]
#   components: sbt verilator sh-toolchain flex bison help2man yosys gnat ghdl
#   (default: all). sbt, Verilator, and the SH toolchain are always installed
#   locally. Other components use system installations when available; set
#   FORCE=1 to rebuild those as well.
set -euo pipefail

REPO=$(cd "$(dirname "$0")/../.." && pwd)
TP=$REPO/tools/third_party
DL=$TP/downloads
BUILD=$TP/build
PREFIX=$REPO/tools/local
JOBS=${JOBS:-$(nproc)}

SBT_VER=1.10.7
HELP2MAN_VER=1.49.3
FLEX_VER=2.6.4
BISON_VER=3.8.2
VERILATOR_VER=5.032
CTNG_VER=1.29.0
YOSYS_VER=0.70
GNAT_VER=15.3.0-1
GHDL_VER=6.0.0

mkdir -p "$DL" "$BUILD" "$PREFIX/bin"
SYS_PATH=$PATH
export PATH=$PATH:$PREFIX/bin   # system tools first

# on_system <cmd>: true if <cmd> is installed outside the repository
on_system() {
  [[ ${FORCE:-0} == 1 ]] && return 1
  local p
  p=$(PATH=$SYS_PATH command -v "$1" 2>/dev/null) || return 1
  [[ $p != "$PREFIX"/* ]] && { echo "=== $1: using system $p"; return 0; }
  return 1
}

log() { printf '\n=== %s\n' "$*"; }

fetch() {  # fetch <url> <file>
  local url=$1 out=$DL/$2
  if [[ ! -s $out ]]; then
    log "download $url"
    curl -fL --retry 3 --retry-all-errors --silent --show-error -C - -o "$out.part" "$url"
    mv "$out.part" "$out"
  fi
}

unpack() {  # unpack <tarball> <dir>  -> fresh $BUILD/<dir>
  rm -rf "${BUILD:?}/$2"
  mkdir -p "$BUILD/$2"
  tar -xf "$DL/$1" -C "$BUILD/$2" --strip-components=1
}

stamp() { [[ -f $PREFIX/.stamp-$1 ]]; }
done_stamp() { touch "$PREFIX/.stamp-$1"; }

build_sbt() {
  [[ -x $PREFIX/bin/sbt ]] && return
  fetch https://github.com/sbt/sbt/releases/download/v$SBT_VER/sbt-$SBT_VER.tgz sbt-$SBT_VER.tgz
  log "install sbt $SBT_VER"
  rm -rf "$PREFIX/sbt"
  tar -xzf "$DL/sbt-$SBT_VER.tgz" -C "$PREFIX"
  ln -sfn ../sbt/bin/sbt "$PREFIX/bin/sbt"
  touch "$PREFIX/sbt/bin/sbt"
  "$PREFIX/bin/sbt" --script-version
  done_stamp sbt-$SBT_VER
}

build_flex() (
  exec 8>"$BUILD/flex.lock"
  flock 8
  on_system flex && return
  stamp flex-$FLEX_VER && return
  fetch https://github.com/westes/flex/releases/download/v$FLEX_VER/flex-$FLEX_VER.tar.gz flex-$FLEX_VER.tar.gz
  unpack flex-$FLEX_VER.tar.gz flex
  log "build flex $FLEX_VER"
  (cd "$BUILD/flex" && ./configure --prefix="$PREFIX" --disable-nls && make -j"$JOBS" && make install)
  done_stamp flex-$FLEX_VER
)

build_help2man() (  # Shared by Verilator and crosstool-NG.
  exec 8>"$BUILD/help2man.lock"
  flock 8
  on_system help2man && return
  stamp help2man-$HELP2MAN_VER && return
  fetch https://ftp.gnu.org/gnu/help2man/help2man-$HELP2MAN_VER.tar.xz help2man-$HELP2MAN_VER.tar.xz
  unpack help2man-$HELP2MAN_VER.tar.xz help2man
  log "build help2man $HELP2MAN_VER"
  (cd "$BUILD/help2man" && ./configure --prefix="$PREFIX" && make && make install)
  done_stamp help2man-$HELP2MAN_VER
)

build_bison() (
  exec 8>"$BUILD/bison.lock"
  flock 8
  on_system bison && return
  stamp bison-$BISON_VER && return
  fetch https://ftp.gnu.org/gnu/bison/bison-$BISON_VER.tar.xz bison-$BISON_VER.tar.xz
  unpack bison-$BISON_VER.tar.xz bison
  log "build bison $BISON_VER"
  (cd "$BUILD/bison" && ./configure --prefix="$PREFIX" --disable-nls && make -j"$JOBS" && make install)
  done_stamp bison-$BISON_VER
)

build_verilator() {
  local installed=
  [[ -x $PREFIX/bin/verilator ]] && installed=$("$PREFIX/bin/verilator" --version)
  [[ $installed == "Verilator $VERILATOR_VER "* ]] && return
  fetch https://github.com/verilator/verilator/archive/refs/tags/v$VERILATOR_VER.tar.gz verilator-$VERILATOR_VER.tar.gz
  unpack verilator-$VERILATOR_VER.tar.gz verilator
  log "build verilator $VERILATOR_VER"
  (cd "$BUILD/verilator" && autoconf && ./configure --prefix="$PREFIX" \
     && make -j"$JOBS" && make install)
  "$PREFIX/bin/verilator" --version
  done_stamp verilator-$VERILATOR_VER
}

build_yosys() {  # yosys >= 0.6x builds with CMake (bundles abc + slang)
  on_system yosys && return
  stamp yosys-$YOSYS_VER && return
  fetch https://github.com/YosysHQ/yosys/releases/download/v$YOSYS_VER/yosys.tar.gz yosys-$YOSYS_VER.tar.gz
  rm -rf "$BUILD/yosys"; mkdir -p "$BUILD/yosys"
  tar -xf "$DL/yosys-$YOSYS_VER.tar.gz" -C "$BUILD/yosys"
  local src=$BUILD/yosys
  [[ -f $src/CMakeLists.txt ]] || src=$(dirname "$(find "$BUILD/yosys" -maxdepth 2 -name CMakeLists.txt | head -1)")
  log "build yosys $YOSYS_VER"
  cmake -S "$src" -B "$src/_build" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DYOSYS_ENABLE_UNIT_TESTS=OFF -DYOSYS_WITH_PYTHON=OFF
  cmake --build "$src/_build" -j"$JOBS"
  cmake --install "$src/_build"
  done_stamp yosys-$YOSYS_VER
}

build_gnat() {  # bootstrap Ada compiler, only used to build GHDL
  stamp gnat-$GNAT_VER && return
  local f=gnat-x86_64-linux-$GNAT_VER.tar.gz
  fetch https://github.com/alire-project/GNAT-FSF-builds/releases/download/gnat-$GNAT_VER/$f $f
  fetch https://github.com/alire-project/GNAT-FSF-builds/releases/download/gnat-$GNAT_VER/$f.sha256 $f.sha256
  log "verify + unpack gnat $GNAT_VER"
  (cd "$DL" && sha256sum -c <(awk -v f="$f" '{print $1"  "f}' "$f.sha256"))
  rm -rf "$PREFIX/gnat"; mkdir -p "$PREFIX/gnat"
  tar -xf "$DL/$f" -C "$PREFIX/gnat" --strip-components=1
  done_stamp gnat-$GNAT_VER
}

build_ghdl() {
  on_system ghdl && return
  stamp ghdl-$GHDL_VER && return
  build_gnat
  fetch https://github.com/ghdl/ghdl/archive/refs/tags/v$GHDL_VER.tar.gz ghdl-$GHDL_VER.tar.gz
  unpack ghdl-$GHDL_VER.tar.gz ghdl
  log "build ghdl $GHDL_VER (mcode backend, synthesis enabled)"
  (cd "$BUILD/ghdl" && mkdir -p build && cd build \
     && PATH=$PREFIX/gnat/bin:$PATH ../configure --prefix="$PREFIX" \
     && PATH=$PREFIX/gnat/bin:$PATH make -j"$JOBS" \
     && PATH=$PREFIX/gnat/bin:$PATH make install)
  done_stamp ghdl-$GHDL_VER
}

# Some minimal Debian installations supply mawk and libtoolize only.
build_ct_host_tool() {
  local name=$1 version=$2 checksum=$3
  command -v "$name" >/dev/null && return
  local archive=$name-$version.tar.xz
  fetch "https://ftp.gnu.org/gnu/$name/$archive" "$archive"
  printf '%s  %s\n' "$checksum" "$DL/$archive" | sha256sum -c -
  unpack "$archive" "$name"
  (cd "$BUILD/$name" && ./configure --prefix="$PREFIX" && make -j"$JOBS" && make install)
}

install_sh_toolchain() (
  local config=$TP/sh-multilib.config
  local active=$PREFIX/sh-none-elf
  local work=$BUILD/sh-multilib
  local ct_dir=$BUILD/crosstool-ng-$CTNG_VER
  local archive=crosstool-ng-$CTNG_VER.tar.xz
  local stamp
  stamp=$(sha256sum < "$config")
  stamp="$CTNG_VER-${stamp%% *}"
  mkdir -p "$work"
  exec 9>"$work/install.lock"
  flock 9
  if [[ -x $active/bin/sh-none-elf-gcc && -x $active/bin/sh-none-elf-g++ &&
        -x $active/bin/sh-none-elf-gdb && -f $active/.j2-multilib ]] &&
     [[ $(< "$active/.j2-multilib") == "$stamp" ]]; then
    return
  fi

  if [[ ! -f $ct_dir/.built || ! -x $ct_dir/ct-ng ]]; then
    build_flex
    build_bison
    build_help2man
    build_ct_host_tool gawk 5.3.1 694db764812a6236423d4ff40ceb7b6c4c441301b72ad502bb5c27e00cd56f78
    build_ct_host_tool libtool 2.5.4 f81f5860666b0bc7d84baddefa60d1cb9fa6fceb2398cc3baca6afaa60266675
    fetch "https://github.com/crosstool-ng/crosstool-ng/releases/download/crosstool-ng-$CTNG_VER/$archive" "$archive"
    printf '%s  %s\n' 1e0c5efcf2af674993b74a1783fe78727c8d34b500ebab07eb1bb0a45c8fcc87 "$DL/$archive" | sha256sum -c -
    unpack "$archive" "crosstool-ng-$CTNG_VER"
    (cd "$ct_dir" && ./configure --enable-local && make -j"$JOBS")
    touch "$ct_dir/.built"
  fi

  # ct-ng cleans its prefix before a build. Always give it a private install.
  local install
  install=$(mktemp -d "$PREFIX/sh-multilib.XXXXXXXX")
  export J2_CT_INSTALL=$install J2_CT_DOWNLOADS=$DL
  unset MAKEFLAGS MFLAGS MAKELEVEL
  cp "$config" "$work/.config"
  (cd "$work" && "$ct_dir/ct-ng" olddefconfig && "$ct_dir/ct-ng" "build.$JOBS")
  python3 "$TP/check-sh-multilib.py" "$install"
  printf '%s\n' "$stamp" > "$install/.j2-multilib"

  # Save the pre-ct-ng directory on the first migration. Subsequent updates
  # replace the public symlink atomically and keep older compilers usable.
  local link=$PREFIX/.sh-none-elf.next
  ln -sfnT "${install##*/}" "$link"
  if [[ -d $active && ! -L $active ]]; then
    local previous
    previous=$(mktemp -d "$PREFIX/sh-previous.XXXXXXXX")
    mv -T "$active" "$previous"
    if ! mv -Tf "$link" "$active"; then
      mv -T "$previous" "$active"
      return 1
    fi
    log "previous SH compiler saved in $previous"
  else
    mv -Tf "$link" "$active"
  fi
)

ALL=(sbt flex bison verilator yosys ghdl sh-toolchain)
for c in "${@:-${ALL[@]}}"; do
  case $c in
    sbt) build_sbt ;;
    flex) build_flex ;;
    bison) build_bison ;;
    help2man) build_help2man ;;
    verilator) build_flex; build_bison; build_help2man; build_verilator ;;
    yosys) build_flex; build_bison; build_yosys ;;
    gnat) build_gnat ;;
    ghdl) build_ghdl ;;
    sh-toolchain) install_sh_toolchain ;;
    *) echo "unknown component $c" >&2; exit 1 ;;
  esac
done
log "done. source tools/env.sh to use the tools"
