package org.linuxmobile.core.distro

import org.linuxmobile.core.model.DistroProfile

/**
 * Official ARM64 Linux distributions supported by Linux Mobile.
 * Uses official cloud image URLs with SHA-256 verification files.
 */
object DistroCatalog {

    val UBUNTU_24_04_XFCE = DistroProfile(
        id = "ubuntu-24.04-xfce-arm64",
        name = "Ubuntu 24.04 LTS (ARM64)",
        version = "24.04 Noble",
        desktop = "XFCE4",
        descriptionAr = "التوزيعة الافتراضية الموصى بها: نواة Linux مستقلة، سطح مكتب XFCE خفيف، متصفح، مدير ملفات Thunar، طرفية، APT، Python وGit.",
        imageUrl = "https://cloud-images.ubuntu.com/noble/current/noble-server-cloudimg-arm64.img",
        checksumUrl = "https://cloud-images.ubuntu.com/noble/current/SHA256SUMS",
        checksumFilename = "noble-server-cloudimg-arm64.img",
        expectedFormat = "qcow2",
        defaultDiskGb = 16,
        estimatedDownloadMb = 620,
        cloudInitPackages = listOf(
            "xfce4",
            "xfce4-goodies",
            "xfce4-terminal",
            "thunar",
            "mousepad",
            "xorg",
            "lightdm",
            "dbus-x11",
            "python3",
            "python3-pip",
            "git",
            "curl",
            "openssh-server",
            "falkon",
            "network-manager",
            "sudo"
        )
    )

    val DEBIAN_12_XFCE = DistroProfile(
        id = "debian-12-xfce-arm64",
        name = "Debian 12 Bookworm (ARM64)",
        version = "12 Bookworm",
        desktop = "XFCE4",
        descriptionAr = "توزيعة مستقرة وخفيفة جداً مناسبة للهواتف ذات الذاكرة المحدودة، مع سطح مكتب XFCE وأدوات البرمجة.",
        imageUrl = "https://cloud.debian.org/images/cloud/bookworm/latest/debian-12-generic-arm64.qcow2",
        checksumUrl = "https://cloud.debian.org/images/cloud/bookworm/latest/SHA512SUMS",
        checksumFilename = "debian-12-generic-arm64.qcow2",
        expectedFormat = "qcow2",
        defaultDiskGb = 12,
        estimatedDownloadMb = 360,
        cloudInitPackages = listOf(
            "xfce4",
            "xfce4-goodies",
            "xfce4-terminal",
            "thunar",
            "mousepad",
            "xorg",
            "lightdm",
            "dbus-x11",
            "python3",
            "python3-pip",
            "git",
            "curl",
            "openssh-server",
            "firefox-esr",
            "sudo"
        )
    )

    val ALL: List<DistroProfile> = listOf(UBUNTU_24_04_XFCE, DEBIAN_12_XFCE)

    fun findById(id: String): DistroProfile? = ALL.firstOrNull { it.id == id }
}
