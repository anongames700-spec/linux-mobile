#!/usr/bin/env bash
set -euo pipefail

# Boots an ARM64 Linux image using the exact same QEMU configuration used by Linux Mobile.
DISK_IMAGE="${1:?Usage: $0 <disk.qcow2> [seed.iso] [QEMU_EFI.fd]}"
SEED_ISO="${2:-}"
EFI_FW="${3:-/usr/share/qemu-efi-aarch64/QEMU_EFI.fd}"
RAM_MB="${RAM_MB:-1536}"
CORES="${CORES:-4}"
VNC_DISPLAY="${VNC_DISPLAY:-1}"

if [[ ! -f "$DISK_IMAGE" ]]; then
  echo "ERROR: Disk image not found: $DISK_IMAGE" >&2
  exit 1
fi

ARGS=(
  -machine virt,gic-version=3
  -accel tcg,thread=multi,tb-size=256
  -cpu cortex-a72
  -smp "$CORES"
  -m "$RAM_MB"
  -bios "$EFI_FW"
  -nodefaults
  -no-reboot
  -drive "if=none,id=hd0,file=${DISK_IMAGE},format=qcow2,cache=writeback,aio=threads,discard=unmap,detect-zeroes=unmap"
  -device virtio-blk-pci,drive=hd0,bootindex=1
  -device virtio-rng-pci
  -device virtio-balloon-pci
  -netdev "user,id=net0,ipv4=on,dns=10.0.2.3,hostfwd=tcp:127.0.0.1:2222-:22"
  -device virtio-net-pci,netdev=net0
  -device virtio-gpu-pci,xres=1024,yres=768
  -display "vnc=127.0.0.1:${VNC_DISPLAY}"
  -device qemu-xhci,id=xhci
  -device usb-kbd
  -device usb-tablet
  -serial mon:stdio
)

if [[ -n "$SEED_ISO" && -f "$SEED_ISO" ]]; then
  ARGS+=(-drive "if=none,id=cidata,file=${SEED_ISO},format=raw,readonly=on" -device virtio-blk-pci,drive=cidata)
fi

echo ">>> Launching qemu-system-aarch64 (VNC 127.0.0.1:$((5900 + VNC_DISPLAY)), SSH 127.0.0.1:2222)"
exec qemu-system-aarch64 "${ARGS[@]}"
