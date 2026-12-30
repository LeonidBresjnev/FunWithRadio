# Embedded DAB+ decoder notices

This application links the vendored welle.io DAB backend and DABlin-derived DAB+ AAC decoder from `native/third_party/welle.io`. The welle.io sources are covered by the license in that directory's `COPYING`; the DAB+ decoder source files carry GPL-3.0-or-later notices. The integrated application must therefore be distributed under GPL-3.0-or-later-compatible terms when this decoder is included. The full license text is available at <https://www.gnu.org/licenses/gpl-3.0.html>.

The corresponding source, local Windows/MSVC changes, CMake integration, and third-party license files are in the project source tree under `native/third_party/welle.io` and `native/`. Preserve the original copyright and license notices when copying or distributing the application.