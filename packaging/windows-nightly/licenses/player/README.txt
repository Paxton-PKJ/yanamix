MediaMP 0.5.1 • Windows x64 native libraries

org.openani.mediamp:mediamp-mpv-runtime-windows-x64:0.5.1
JAR SHA-256 80da20bd37307f3848bb94e67dee067156dc2f264401814ca7705b33617a8a55
https://github.com/open-ani/mediamp/blob/aef79a3d1a736cf40ecad68250a2e2f8ed92918b/README.md#license

DLLs.tsv lists all 37 DLLs in this JAR. Digest values cover the uncompressed
members. The source and notice columns use paths relative to this directory.

MediaMP and its submodules

MediaMP identifies the JNI wrapper as Apache-2.0 and the Windows mpv build
as LGPL-2.1-or-later. The JNI source directory and mpv and FFmpeg gitlinks
in DLLs.tsv come from the pinned MediaMP tree. The JAR identifies the wrapper.
Its source filenames are embedded in the DLL. The mpv DLL records -Dgpl=false.
All seven FFmpeg DLLs contain the LGPL 2.1 or later string, product version
8.0.1 and --enable-libdav1d. The PE file versions describe individual ABIs.
The companion source ZIP supplies the publisher's pinned MediaMP revision,
the three submodule snapshots, upstream patches and build scripts. This is
based on the publisher's source identification, not a bit-for-bit rebuild.

The MediaMP build installs dav1d as a static library for FFmpeg. avcodec-62.dll
contains the dav1d decoder name and implementation references. See dav1d.txt
from the COPYING file at the following submodule revision.
https://github.com/videolan/dav1d/tree/54706fc6bc0cdecab7e9593974a4039cc038fca7
https://github.com/open-ani/mediamp/blob/aef79a3d1a736cf40ecad68250a2e2f8ed92918b/buildSrc/src/main/kotlin/ffmpeg/Dav1dTasks.kt

MSYS2 UCRT64 packages

28 DLLs match the ucrt64/bin/ members of 26 MSYS2 archives byte for byte.
Join DLLs.tsv to MSYS2.tsv by package and version. Each archive URL and digest
identifies the package inspected. Its .BUILDINFO pkgbuild_sha256sum matches
the linked PKGBUILD file. See its source array for upstream inputs and local
patches. The matching recipes can be shared by multiple repository commits.
The archive comparisons used HTTPS downloads without signature verification.

License metadata describes whole packages, including tools, documentation
and optional plugins. See gettext-runtime.txt for libintl, lcms2.txt for the
Little CMS core and GPL-3.0.txt for the separately licensed fast_float plugin.
Both GCC runtime DLLs have the GCC Runtime Library Exception in addition to
GPLv3. See GCC-exception-3.1.txt for the conditions. FreeType uses the FTL option.
Portions of this software are copyright © 1996-2026 The FreeType Project
(https://freetype.org). All rights reserved.
https://github.com/freetype/freetype/blob/VER-2-14-3/include/freetype/freetype.h

Notice paths in MSYS2.tsv refer to ucrt64/share/licenses/<package>/ unless a
URL is given. The shared Apache and LGPL files cover repeated terms. The
OpenSSL LICENSE and the libplacebo LICENSE end at the terms, before the
application appendix. OpenSSL attribution from the 3.6.5 README follows.
Copyright (c) 1998-2026 The OpenSSL Project Authors
Copyright (c) 1995-1998 Eric A. Young, Tim J. Hudson
https://github.com/openssl/openssl/blob/openssl-3.6.5/README.md

Selected shaderc build inputs

The matched shaderc archive records glslang 16.3.0-1, SPIRV-Headers
2~1.4.357.0-1 and SPIRV-Tools 3~1.4.357.0-1 in .BUILDINFO. The DLL contains
the glslang 16.3.0 identification. These supplemental notices follow those
versions. The exact set of linked objects still needs confirmation.

glslang.txt and glslang-gl-types.txt (opening license comment)
https://github.com/KhronosGroup/glslang/blob/16.3.0/LICENSE.txt
https://github.com/KhronosGroup/glslang/blob/16.3.0/glslang/MachineIndependent/gl_types.h
spirv-headers.txt
https://github.com/KhronosGroup/SPIRV-Headers/blob/vulkan-sdk-1.4.357.0/LICENSE
../Apache-2.0.txt
https://github.com/KhronosGroup/SPIRV-Tools/blob/vulkan-sdk-1.4.357.0/LICENSE

For FriBidi, gettext, GLib, Graphite2, libiconv and libplacebo, the companion
ZIP contains the MSYS2 source packages including PKGBUILD and patches. The
recipes match the binary archives' .BUILDINFO hashes. See ../sources.json.
The package-level metadata does not enumerate every statically linked object.
