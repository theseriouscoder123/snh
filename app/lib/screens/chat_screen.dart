import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../engine/jobs.dart';
import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../ui/components.dart';
import '../ui/permissions.dart';
import '../widgets/mesh_bar.dart';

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
  bool _talking = false;
  bool _hasText = false;

  /// The finger is on the mic right now (recording may still be starting).
  bool _pressed = false;
  final _talkWatch = Stopwatch();
  Timer? _talkTick;

  /// Push-to-talk: hold the mic, speak, let go to send to the whole group (multi-hop, like any file).
  /// Starts recording the moment the finger goes down (no long-press delay, so the first word isn't lost).
  Future<void> _talkStart() async {
    if (_talking || _sending) return;
    _pressed = true;
    if (!await ensurePermission(context, widget.engine, 'microphone')) {
      _pressed = false;
      return;
    }
    // Asking for permission takes the finger off the button: this press only grants it.
    if (!_pressed || !mounted) return;
    final error = await widget.engine.recordStart('voice-${DateTime.now().millisecondsSinceEpoch}');
    if (!mounted) return;
    if (error != null) {
      _pressed = false;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Can\'t record: $error')));
      return;
    }
    _talkWatch
      ..reset()
      ..start();
    _talkTick = Timer.periodic(const Duration(milliseconds: 250), (_) => setState(() {}));
    setState(() => _talking = true);
    // Let go while the recorder was still starting: finish now (too short ones are dropped by the recorder).
    if (!_pressed) _talkEnd();
  }

  Future<void> _talkEnd() async {
    _pressed = false;
    if (!_talking) return;
    _talkTick?.cancel();
    _talkWatch.stop();
    setState(() => _talking = false);
    final r = await widget.engine.recordStop();
    if (!mounted) return;
    if (r == null) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Hold the mic while you speak, let go to send')));
      return;
    }
    final s = (r.ms / 1000).round();
    setState(() => _sending = true);
    final error = await widget.engine.sendFile(r.path, name: 'Voice ${s ~/ 60}m${(s % 60).toString().padLeft(2, '0')}s.m4a', mime: 'audio/mp4');
    if (!mounted) return;
    setState(() => _sending = false);
    if (error != null) ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Not sent: $error')));
  }

  @override
  void initState() {
    super.initState();
    widget.engine.chatOpen++; // messages count as seen while this screen is open (no banner, no badge)
  }

  @override
  void dispose() {
    widget.engine.chatOpen--;
    _talkTick?.cancel();
    if (_talking) widget.engine.recordStop();
    _text.dispose();
    _scroll.dispose();
    super.dispose();
  }

  Future<void> _send() async {
    final t = _text.text.trim();
    if (t.isEmpty) return;
    _text.clear();
    setState(() => _hasText = false);
    await widget.engine.sendChat(t);
  }

  /// Attach: a photo from the camera, or several photos and videos at once.
  Future<void> _attach() async {
    final source = await showModalBottomSheet<String>(
      context: context,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          ListTile(
            leading: const Icon(Icons.photo_camera_rounded),
            title: const Text('Camera'),
            subtitle: const Text('Take a photo and send it'),
            onTap: () => Navigator.pop(context, 'camera'),
          ),
          ListTile(
            leading: const Icon(Icons.photo_library_outlined),
            title: const Text('Photos and videos'),
            subtitle: const Text('Choose one or several'),
            onTap: () => Navigator.pop(context, 'gallery'),
          ),
          const SizedBox(height: 8),
        ]),
      ),
    );
    if (source == null || !mounted) return;
    final List<XFile> files;
    if (source == 'camera') {
      if (!await ensurePermission(context, widget.engine, 'camera')) return;
      final x = await _picker.pickImage(source: ImageSource.camera, imageQuality: 85);
      files = [?x];
    } else {
      files = await _picker.pickMultipleMedia(limit: _maxFiles);
    }
    if (files.isEmpty || !mounted) return;
    setState(() => _sending = true);
    final errors = <String>[];
    // One after another: each file is split into packets and flooded through the group, so sending them all at once
    // would only make them compete.
    for (final x in files.take(_maxFiles)) {
      final error = await widget.engine.sendFile(x.path, name: x.name, mime: x.mimeType ?? _mimeOf(x.name));
      if (error != null) errors.add('${x.name}: $error');
    }
    if (!mounted) return;
    setState(() => _sending = false);
    if (errors.isNotEmpty) {
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('Not sent: ${errors.join('; ')}')));
    }
  }

  static const _maxFiles = 10;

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
            MeshBar(engine: widget.engine),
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
                padding: const EdgeInsets.fromLTRB(4, 8, 8, 8),
                decoration: BoxDecoration(
                  color: s.surface,
                  border: Border(top: BorderSide(color: s.outlineVariant)),
                ),
                // Buttons sit at the bottom, next to the last line, as the text box grows; send and mic share one slot.
                child: Row(crossAxisAlignment: CrossAxisAlignment.end, children: [
                  SizedBox.square(
                    dimension: 48,
                    child: IconButton(
                      tooltip: 'Share photos or videos with the group',
                      onPressed: _sending || _talking ? null : _attach,
                      icon: _sending
                          ? const SizedBox(width: 20, height: 20, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.attach_file_rounded),
                    ),
                  ),
                  Expanded(
                    child: _talking
                        ? Container(
                            height: 48,
                            padding: const EdgeInsets.symmetric(horizontal: 14),
                            decoration: BoxDecoration(color: s.errorContainer, borderRadius: BorderRadius.circular(24)),
                            child: Row(children: [
                              Icon(Icons.fiber_manual_record_rounded, color: s.error, size: 16),
                              const SizedBox(width: 8),
                              Expanded(
                                child: Text('${(_talkWatch.elapsedMilliseconds / 1000).toStringAsFixed(0)} s · let go to send',
                                    style: text.bodyMedium?.copyWith(color: s.onErrorContainer), maxLines: 1, overflow: TextOverflow.ellipsis),
                              ),
                            ]),
                          )
                        : TextField(
                            controller: _text,
                            minLines: 1,
                            maxLines: 4,
                            maxLength: 2000,
                            textCapitalization: TextCapitalization.sentences,
                            decoration: const InputDecoration(hintText: 'Message everyone', counterText: ''),
                            onChanged: (v) {
                              if (v.trim().isNotEmpty != _hasText) setState(() => _hasText = v.trim().isNotEmpty);
                            },
                            onSubmitted: (_) => _send(),
                          ),
                  ),
                  const SizedBox(width: 8),
                  SizedBox.square(
                    dimension: 48,
                    child: _hasText
                        ? IconButton.filled(tooltip: 'Send', onPressed: _send, icon: const Icon(Icons.send_rounded))
                        : _HoldToTalk(
                            talking: _talking,
                            enabled: !_sending,
                            onDown: _talkStart,
                            onUp: _talkEnd,
                          ),
                  ),
                ]),
              ),
            ),
          ]),
        );
      },
    );
  }
}

/// The mic: recording runs exactly while the finger is down. A raw [Listener] (not a long press inside an
/// IconButton, whose tooltip fought for the same gesture) so it starts at once and always sees the finger lift.
class _HoldToTalk extends StatelessWidget {
  const _HoldToTalk({required this.talking, required this.enabled, required this.onDown, required this.onUp});

  final bool talking;
  final bool enabled;
  final VoidCallback onDown;
  final VoidCallback onUp;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    return Semantics(
      button: true,
      label: 'Hold to record a voice message',
      child: Listener(
        onPointerDown: enabled ? (_) => onDown() : null,
        onPointerUp: enabled ? (_) => onUp() : null,
        onPointerCancel: enabled ? (_) => onUp() : null,
        child: AnimatedScale(
          scale: talking ? 1.15 : 1,
          duration: const Duration(milliseconds: 120),
          child: Material(
            color: !enabled ? s.onSurface.withValues(alpha: 0.12) : (talking ? s.error : s.primary),
            shape: const CircleBorder(),
            child: Icon(talking ? Icons.mic_rounded : Icons.mic_none_rounded, color: talking ? s.onError : s.onPrimary),
          ),
        ),
      ),
    );
  }
}

class _Empty extends StatelessWidget {
  const _Empty({required this.extendedRange});

  final bool extendedRange;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    // Scrolls so it still fits with large text and the keyboard open.
    return Center(
      child: SingleChildScrollView(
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
            if (item.isFile && (item.fileMime ?? '').startsWith('audio/'))
              _VoiceNote(item: item, engine: engine)
            else if (item.isFile && (item.fileMime ?? '').startsWith('image/')) ...[
              GestureDetector(
                onTap: () => _file(context, false),
                child: ClipRRect(
                  borderRadius: BorderRadius.circular(10),
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(maxHeight: 220),
                    child: Image.file(File(item.filePath!), cacheWidth: 600, fit: BoxFit.cover,
                        errorBuilder: (_, _, _) => const Icon(Icons.broken_image_outlined)),
                  ),
                ),
              ),
              Row(mainAxisSize: MainAxisSize.min, children: [
                Text('${(item.fileSize / 1024).toStringAsFixed(0)} KB', style: text.bodySmall),
                TextButton(onPressed: () => _file(context, true), child: const Text('Share')),
              ]),
            ] else if (item.isFile) ...[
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

/// A voice message: play / stop, and its length (from the name the sender gave it).
class _VoiceNote extends StatefulWidget {
  const _VoiceNote({required this.item, required this.engine});
  final ChatItem item;
  final MeshEngine engine;

  @override
  State<_VoiceNote> createState() => _VoiceNoteState();
}

class _VoiceNoteState extends State<_VoiceNote> {
  static _VoiceNoteState? _playing; // one at a time
  Timer? _done;

  Future<void> _toggle() async {
    if (_playing == this) {
      await widget.engine.stopAudio();
      _stopped();
      return;
    }
    _playing?._stopped();
    final ms = await widget.engine.playAudio(widget.item.filePath!);
    if (ms == null || !mounted) return;
    setState(() => _playing = this);
    _done = Timer(Duration(milliseconds: ms + 200), _stopped);
  }

  void _stopped() {
    _done?.cancel();
    if (_playing == this) _playing = null;
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    _done?.cancel();
    if (_playing == this) _playing = null;
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final len = RegExp(r'(\d+)m(\d+)s').firstMatch(widget.item.fileName ?? '');
    final playing = _playing == this;
    return Row(mainAxisSize: MainAxisSize.min, children: [
      IconButton.filledTonal(
        tooltip: playing ? 'Stop' : 'Play voice message',
        onPressed: _toggle,
        icon: Icon(playing ? Icons.stop_rounded : Icons.play_arrow_rounded),
      ),
      const SizedBox(width: 8),
      Icon(Icons.graphic_eq_rounded, color: playing ? Theme.of(context).colorScheme.primary : null),
      const SizedBox(width: 8),
      Text(len == null ? 'Voice message' : 'Voice · ${len[1]}:${len[2]}', style: text.bodyMedium),
    ]);
  }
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
