#!/usr/bin/env bash
set -euo pipefail

# Prepares an official Ubuntu 24.04 LTS ARM64 cloud image with XFCE4 cloud-init seed ISO.
OUT_DIR="${1:-./images/ubuntu-24.04-xfce-arm64}"
DISK_SIZE="${DISK_SIZE:-16G}"
IMG_URL="https://cloud-images.ubuntu.com/noble/current/noble-server-cloudimg-arm64.img"
SHA_URL="https://cloud-images.ubuntu.com/noble/current/SHA256SUMS"
IMG_NAME="noble-server-cloudimg-arm64.img"

mkdir -p "$OUT_DIR/cidata"

echo ">>> Downloading official Ubuntu 24.04 ARM64 cloud image..."
curl -fSL -C - "$IMG_URL" -o "$OUT_DIR/$IMG_NAME"
curl -fSL "$SHA_URL" -o "$OUT_DIR/SHA256SUMS"

echo ">>> Verifying SHA-256..."
(cd "$OUT_DIR" && grep " $IMG_NAME$" SHA256SUMS | sha256sum -c -)

echo ">>> Resizing virtual disk to ${DISK_SIZE}..."
qemu-img resize "$OUT_DIR/$IMG_NAME" "$DISK_SIZE"

cat > "$OUT_DIR/cidata/meta-data" <<EOF
instance-id: linux-mobile-ubuntu-2404
local-hostname: linux-mobile
EOF

cat > "$OUT_DIR/cidata/user-data" <<EOF
#cloud-config
hostname: linux-mobile
users:
  - name: linux
    groups: sudo,adm,audio,video,plugdev
    shell: /bin/bash
    sudo: ALL=(ALL) NOPASSWD:ALL
    lock_passwd: false
    plain_text_passwd: 'linux'
ssh_pwauth: true
package_update: true
packages:
  - xfce4
  - xfce4-goodies
  - xfce4-terminal
  - thunar
  - mousepad
  - xorg
  - lightdm
  - dbus-x11
  - python3
  - python3-pip
  - git
  - curl
  - openssh-server
  - falkon
write_files:
  - path: /etc/lightdm/lightdm.conf.d/50-autologin.conf
    content: |
      [Seat:*]
      autologin-user=linux
      autologin-user-timeout=0
      user-session=xfce
runcmd:
  - systemctl set-default graphical.target
  - systemctl enable lightdm
  - systemctl restart lightdm || true
EOF

if command -v genisoimage >/dev/null 2>&1; then
  genisoimage -output "$OUT_DIR/seed.iso" -volid cidata -joliet -rock "$OUT_DIR/cidata/user-data" "$OUT_DIR/cidata/meta-data"
elif command -v mkisofs >/dev/null 2>&1; then
  mkisofs -output "$OUT_DIR/seed.iso" -volid cidata -joliet -rock "$OUT_DIR/cidata/user-data" "$OUT_DIR/cidata/meta-data"
else
  echo "NOTE: Install genisoimage or cloud-localds to generate seed.iso on host (the Android app includes CloudInitIsoBuilder.kt)."
fi

echo ">>> Ubuntu 24.04 ARM64 XFCE assets ready in $OUT_DIR"
