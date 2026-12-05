import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';

/// Group chat and file sharing over the multi-hop layer: messages and files reach every phone in the group, including
/// phones out of the coordinator's radio range, by hopping phone to phone. Each message shows the way it came.
class ChatScreen extends StatefulWidget {
  const ChatScreen({super.key, required this.engine});

  final MeshEngine engine;

  @override
  State<ChatScreen> createState() => _ChatScreenState();
}

class _ChatScreenState extends State<ChatScreen> {
  final _text = TextEditingController();
  final _scroll = ScrollController();
  final _picker = ImagePicker();
  int _shown = 0;
  bool _sending = false;

  @override
  void dispose() {
    _text.dispose();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _send() async {
    final t = _text.text.trim();
    if (t.isEmpty) return;
    _text.clear();
    await widget.engine.sendChat(t);
  }

  Future<void> _attach() async {
    final x = await _picker.pickMedia();
    if (x == null || !mounted) return;
    setState(() => _sending = true);
    final error = await widget.engine.sendFile(x.path, name: x.name, mime: x.mimeType ?? _mimeOf(x.name));
    if (!mounted) return;
    setState(() => _sending = false);
    if (error != null) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Not sent: $error')));
  }

  static String _mimeOf(String name) {
    final ext = name.split('.').last.toLowerCase();
    return switch (ext) {
      'jpg' || 'jpeg' => 'image/jpeg',
      'png' => 'image/png',
      'webp' => 'image/webp',
      'mp4' => 'video/mp4',
      'pdf' => 'application/pdf',
      _ => 'application/octet-stream',
    };
  }

  void _followNewMessages(int count) {
    if (count == _shown) return;
    _shown = count;
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (_scroll.hasClients) {
        _scroll.animateTo(_scroll.position.maxScrollExtent, duration: const Duration(milliseconds: 250), curve: Curves.easeOut);
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<MeshState>(
      stream: widget.engine.states,
      builder: (context, snap) {
        final st = snap.data ?? const MeshState();
        final text = Theme.of(context).textTheme;
        final s = Theme.of(context).colorScheme;
        _followNewMessages(st.chat.length);
        final reach = st.hop.reachable;
        final far = reach.where((r) => r.hops > 1).length;
        return Scaffold(
          appBar: AppBar(
            title: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
              const Text('Group chat'),
              Text(
                '${plural(reach.length, 'phone')} reachable${far > 0 ? ' · $far through others' : ''}'
                '${st.hop.extendedRange ? ' · extended range' : ''}',
                style: text.bodySmall,
              ),
            ]),
          ),
          body: Column(children: [
            if (st.simulated) const SimulatedBanner(),
            Expanded(
              child: st.chat.isEmpty
                  ? _Empty(extendedRange: st.hop.extendedRange)
                  : ListView.builder(
                      controller: _scroll,
                      padding: const EdgeInsets.fromLTRB(kPagePadding, 12, kPagePadding, 12),
                      itemCount: st.chat.length,
                      itemBuilder: (context, i) => _Bubble(item: st.chat[i], engine: widget.engine),
                    ),
            ),
            SafeArea(
              top: false,
              child: Container(
                padding: const EdgeInsets.fromLTRB(8, 8, 8, 8),
                decoration: BoxDecoration(
                  color: s.surface,
                  border: Border(top: BorderSide(color: s.outlineVariant)),
                ),
                child: Row(children: [
                  IconButton(
                    tooltip: 'Share a photo or video with the group',
                    onPressed: _sending ? null : _attach,
                    icon: _sending
                        ? const SizedBox(width: 20, height: 20, child: CircularProgressIndicator(strokeWidth: 2))
                        : const Icon(Icons.attach_file_rounded),
                  ),
                  Expanded(
                    child: TextField(
                      controller: _text,
                      minLines: 1,
                      maxLines: 4,
                      maxLength: 2000,
                      textCapitalization: TextCapitalization.sentences,
                      decoration: const InputDecoration(hintText: 'Message everyone', counterText: ''),
                      onSubmitted: (_) => _send(),
                    ),
                  ),
                  IconButton.filled(tooltip: 'Send', onPressed: _send, icon: const Icon(Icons.send_rounded)),
                ]),
              ),
            ),
          ]),
        );
      },
    );
  }
}

class _Empty extends StatelessWidget {
  const _Empty({required this.extendedRange});

  final bool extendedRange;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(32),
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          Icon(Icons.forum_outlined, size: 44, color: Theme.of(context).colorScheme.onSurfaceVariant),
          const SizedBox(height: 10),
          Text('No messages yet', style: text.titleMedium),
          const SizedBox(height: 6),
          Text(
            extendedRange
                ? 'Messages and files reach every phone in the group, even the ones out of range, by hopping through the '
                    'phones in between. No internet needed.'
                : 'Messages and files reach every phone in the mesh. No internet needed.',
            textAlign: TextAlign.center,
            style: text.bodyMedium,
          ),
        ]),
      ),
    );
  }
}

class _Bubble extends StatelessWidget {
  const _Bubble({required this.item, required this.engine});

  final ChatItem item;
  final MeshEngine engine;

  Future<void> _file(BuildContext context, bool share) async {
    final path = item.filePath;
    if (path == null) return;
    final mime = item.fileMime ?? 'application/octet-stream';
    final error = share ? await engine.shareFile(path, mime, title: 'Send ${item.fileName ?? 'file'}') : await engine.openFile(path, mime);
    if (error != null && context.mounted) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Couldn\'t ${share ? 'share' : 'open'} it: $error')));
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final mine = item.mine;
    // The way it came: sender > the phones that passed it on > here.
    final route = item.path.length > 1 ? 'via ${item.path.skip(1).join(' › ')}' : 'direct';
    return Align(
      alignment: mine ? Alignment.centerRight : Alignment.centerLeft,
      child: ConstrainedBox(
        constraints: BoxConstraints(maxWidth: MediaQuery.sizeOf(context).width * 0.8),
        child: Container(
          margin: const EdgeInsets.only(bottom: 10),
          padding: const EdgeInsets.fromLTRB(12, 8, 12, 10),
          decoration: BoxDecoration(
            color: mine ? s.primaryContainer : s.surfaceContainerHighest,
            borderRadius: BorderRadius.circular(14),
            border: mine ? null : Border(left: BorderSide(color: phoneColor(item.from), width: 4)),
          ),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Semantics(
              label: mine ? 'You' : '${item.from}, ${plural(item.hops, 'hop')}, $route',
              excludeSemantics: true,
              child: Text(
                mine ? 'You' : '${item.from} · ${plural(item.hops, 'hop')} · $route',
                style: text.labelSmall?.copyWith(color: mine ? s.onPrimaryContainer : s.onSurfaceVariant),
              ),
            ),
            const SizedBox(height: 4),
            if (item.text != null) Text(item.text!, style: text.bodyMedium?.copyWith(color: mine ? s.onPrimaryContainer : null)),
            if (item.isFile) ...[
              Row(mainAxisSize: MainAxisSize.min, children: [
                Icon(_icon(item.fileMime), size: 20),
                const SizedBox(width: 8),
                Flexible(child: Text(item.fileName ?? 'file', overflow: TextOverflow.ellipsis, style: text.bodyMedium)),
                const SizedBox(width: 8),
                Text('${(item.fileSize / 1024).toStringAsFixed(0)} KB', style: text.bodySmall),
              ]),
              Row(mainAxisSize: MainAxisSize.min, children: [
                TextButton(onPressed: () => _file(context, false), child: const Text('Open')),
                TextButton(onPressed: () => _file(context, true), child: const Text('Share')),
              ]),
            ],
          ]),
        ),
      ),
    );
  }

  static IconData _icon(String? mime) => switch (mime ?? '') {
        final m when m.startsWith('image/') => Icons.image_outlined,
        final m when m.startsWith('video/') => Icons.movie_outlined,
        'application/pdf' => Icons.picture_as_pdf_outlined,
        _ => Icons.insert_drive_file_outlined,
      };
}

/// Mesh tab: who is reachable through the group's links, and how far (multi-hop).
class HopReachCard extends StatelessWidget {
  const HopReachCard({super.key, required this.state, required this.engine});

  final MeshState state;
  final MeshEngine engine;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final reach = state.hop.reachable;
    return AppCard(
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Icon(Icons.share_location_rounded),
          const SizedBox(width: 10),
          Expanded(child: Text(state.hop.extendedRange ? 'Group reach · extended range' : 'Group reach', style: text.titleSmall)),
          TextButton.icon(
            onPressed: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => ChatScreen(engine: engine))),
            icon: const Icon(Icons.forum_outlined),
            label: const Text('Chat'),
          ),
        ]),
        const SizedBox(height: 6),
        if (reach.isEmpty)
          Text('Listening for the group…', style: text.bodySmall)
        else
          for (final r in reach)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 4),
              child: Row(children: [
                Container(width: 10, height: 10, decoration: BoxDecoration(color: phoneColor(r.name), shape: BoxShape.circle)),
                const SizedBox(width: 10),
                Expanded(
                  child: Text(
                    '${r.name}${r.role == 'relay' ? ' (out of the coordinator\'s range)' : r.role == 'coordinator' ? ' (coordinator)' : ''}',
                    style: text.bodyMedium,
                  ),
                ),
                Text(r.hops == 1 ? 'direct' : '${r.hops} hops via ${r.via}', style: text.bodySmall),
              ]),
            ),
        if (state.hop.neighbours.isNotEmpty || state.hop.forwarded > 0) ...[
          const SizedBox(height: 6),
          Text(
            '${state.hop.neighbours.isEmpty ? '' : 'Hop links: ${state.hop.neighbours.join(', ')}. '}'
            'Passed on ${plural(state.hop.forwarded, 'packet')} for others.',
            style: text.bodySmall,
          ),
        ],
      ]),
    );
  }
}
