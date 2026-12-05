import 'dart:convert';

import 'models.dart';

/// Feature: persistent groups. The last real group this phone started or joined, so the same phones (for example old
/// phones kept on chargers in a drawer) form the same cluster again without scanning a code.
///
/// Why storing the pairing code is acceptable: it lives only in this app's private storage on this phone (like the
/// Relay number), is never logged or sent anywhere, and the user can forget it in one tap. Anyone holding it could
/// already join the group from the QR, so keeping it does not widen who can join.
class SavedGroup {
  const SavedGroup({
    required this.code,
    required this.role,
    this.mesh = '',
    this.extendedRange = false,
    this.requireApproval = true,
    this.autoRejoin = false,
    this.savedAt = 0,
  });

  final String code;
  final MeshRole role;

  /// The coordinator's name (empty when joined by typing the code).
  final String mesh;
  final bool extendedRange;

  /// Coordinator only: ask before each phone joins.
  final bool requireApproval;

  /// Open straight into this group when the app starts.
  final bool autoRejoin;
  final int savedAt;

  bool get isCoordinator => role == MeshRole.coordinator;

  /// The code with all but the last two digits hidden, for the screen.
  String get maskedCode => code.length <= 2 ? code : '${'•' * (code.length - 2)}${code.substring(code.length - 2)}';

  String get title => isCoordinator ? 'Your group' : (mesh.isEmpty ? 'Last group' : "$mesh's group");

  SavedGroup copyWith({bool? autoRejoin, String? mesh}) => SavedGroup(
        code: code,
        role: role,
        mesh: mesh ?? this.mesh,
        extendedRange: extendedRange,
        requireApproval: requireApproval,
        autoRejoin: autoRejoin ?? this.autoRejoin,
        savedAt: savedAt,
      );

  /// Saving a new group keeps the auto-rejoin choice only if it is the same group (same code and role).
  SavedGroup replacing(SavedGroup? old) =>
      old != null && old.code == code && old.role == role ? copyWith(autoRejoin: old.autoRejoin, mesh: mesh.isEmpty ? old.mesh : null) : this;

  String encode() => jsonEncode({
        'code': code,
        'role': role.name,
        'mesh': mesh,
        'extendedRange': extendedRange,
        'requireApproval': requireApproval,
        'autoRejoin': autoRejoin,
        'savedAt': savedAt,
      });

  /// Null for anything missing or malformed (the group is then simply not offered).
  static SavedGroup? decode(String? raw) {
    if (raw == null || raw.isEmpty) return null;
    try {
      final j = jsonDecode(raw) as Map<String, dynamic>;
      final code = j['code'] as String? ?? '';
      final role = switch (j['role']) { 'coordinator' => MeshRole.coordinator, 'worker' => MeshRole.worker, _ => null };
      if (!RegExp(r'^\d{6}$').hasMatch(code) || role == null) return null;
      return SavedGroup(
        code: code,
        role: role,
        mesh: j['mesh'] as String? ?? '',
        extendedRange: j['extendedRange'] as bool? ?? false,
        requireApproval: j['requireApproval'] as bool? ?? true,
        autoRejoin: j['autoRejoin'] as bool? ?? false,
        savedAt: (j['savedAt'] as num?)?.toInt() ?? 0,
      );
    } on Object {
      return null;
    }
  }
}
