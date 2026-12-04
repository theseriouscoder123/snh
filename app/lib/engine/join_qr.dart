/// Feature #7: what the coordinator's QR code holds, so a phone can join by scanning instead of typing.
///
/// Format: `devicemesh:join?code=482913&mesh=Pixel8`. The code is the pairing code: the same secret shown on the
/// coordinator's screen, so the QR is exactly as private as the code (and with approval on, the coordinator still taps
/// Approve for every phone). [mesh] is only shown to the person joining, so they know which mesh they're joining.
class JoinQr {
  const JoinQr(this.code, this.mesh);

  final String code;
  final String mesh;

  /// Returned by the scanner when the person chose to type the code instead.
  static const manual = JoinQr('', '');
  bool get isManual => code.isEmpty;

  String encode() => Uri(scheme: 'devicemesh', path: 'join', queryParameters: {'code': code, 'mesh': mesh}).toString();

  /// Null if [raw] isn't a DeviceMesh join code (e.g. someone scanned a different QR code).
  static JoinQr? parse(String raw) {
    final uri = Uri.tryParse(raw.trim());
    if (uri == null || uri.scheme != 'devicemesh' || uri.path != 'join') return null;
    final code = uri.queryParameters['code'] ?? '';
    if (!RegExp(r'^\d{6,12}$').hasMatch(code)) return null;
    return JoinQr(code, uri.queryParameters['mesh'] ?? '');
  }
}
