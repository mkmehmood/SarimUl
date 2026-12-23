/// Canonicalizer from docs/flutter/PARITY.md section 2: makes scenario output comparable between runtimes.
///
/// * every minted id (UUID-shaped strings plus anything in [mintedIds]) becomes `id#<n>` by first appearance;
/// * values under the [maskKeys] become `ts#` unless the key is listed in [keepKeys].
final RegExp _uuid = RegExp(
  r'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$',
);

const Set<String> defaultMaskKeys = {
  'createdAt',
  'updatedAt',
  'deletedAt',
  'lastModified',
  'syncedAt',
};

Object? canonicalize(
  Object? value, {
  Set<String> mintedIds = const {},
  Set<String> maskKeys = defaultMaskKeys,
  Set<String> keepKeys = const {},
}) {
  final numbering = <String, int>{};
  String idFor(String s) => 'id#${numbering.putIfAbsent(s, () => numbering.length + 1)}';

  Object? walk(Object? v, String? key) {
    if (v is Map) {
      return {for (final e in v.entries) e.key: walk(e.value, e.key as String?)};
    }
    if (v is List) return [for (final x in v) walk(x, key)];
    if (key != null && maskKeys.contains(key) && !keepKeys.contains(key) && v != null) return 'ts#';
    if (v is String && (_uuid.hasMatch(v) || mintedIds.contains(v))) return idFor(v);
    return v;
  }

  return walk(value, null);
}
