import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/mesh_engine.dart';
import '../engine/models.dart';
import '../screens/chat_screen.dart';
import '../screens/speakers_screen.dart';
import '../screens/trust_screen.dart' show InUseBanner;
import 'components.dart';

/// What stays on screen whatever page is open, so it sits above the app's navigator:
/// - the red "microphone / camera in use" bar (feature #9);
/// - a banner when a chat message arrives and the chat isn't open (tap to open it);
/// - a "now playing" bar on phones following synced speakers (tap for the player, or mute this phone);
/// - when the coordinator closes the mesh, every open page closes and the start screen says why.
class SessionOverlays extends StatefulWidget {
  const SessionOverlays({super.key, required this.engine, required this.navigator, required this.child});

  final MeshEngine engine;
  final GlobalKey<NavigatorState> navigator;
  final Widget child;

  @override
  State<SessionOverlays> createState() => _SessionOverlaysState();
}

class _SessionOverlaysState extends State<SessionOverlays> {
  StreamSubscription<MeshState>? _sub;
  MeshState _st = const MeshState();
  int _others = 0;
  ChatItem? _banner;
  Timer? _hide;

  @override
  void initState() {
    super.initState();
    _sub = widget.engine.states.listen(_onState);
  }

  @override
  void dispose() {
    _sub?.cancel();
    _hide?.cancel();
    super.dispose();
  }

  void _onState(MeshState st) {
    final was = _st;
    // The coordinator closed the mesh: close every page this phone had open, back to the start screen, and say why.
    if (was.running && !st.running && st.ended == 'closed') _meshClosed();
    // A new message from another phone while the chat isn't open: a short banner.
    final others = st.chat.where((c) => !c.mine).length;
    if (was.running && st.running && others > _others && widget.engine.chatOpen == 0) {
      _banner = st.chat.lastWhere((c) => !c.mine);
      _hide?.cancel();
      _hide = Timer(const Duration(seconds: 5), () => setState(() => _banner = null));
    }
    if (!st.running) {
      _banner = null;
      widget.engine.chatSeen = 0;
    }
    _others = others;
    setState(() => _st = st);
  }

  void _meshClosed() {
    final nav = widget.navigator.currentState;
    if (nav == null) return;
    nav.popUntil((r) => r.isFirst);
    WidgetsBinding.instance.addPostFrameCallback((_) {
      final ctx = nav.overlay?.context;
      if (ctx == null || !ctx.mounted) return;
      showDialog<void>(
        context: ctx,
        builder: (context) => AlertDialog(
          icon: const Icon(Icons.power_settings_new_rounded),
          title: const Text('The mesh was closed'),
          content: const Text('The coordinator closed the mesh for everyone. This phone has left it and deleted the '
              'results it held. You can join or start another one here.'),
          actions: [FilledButton(onPressed: () => Navigator.pop(context), child: const Text('OK'))],
        ),
      );
    });
  }

  void _open(Widget Function() page) {
    setState(() => _banner = null);
    widget.navigator.currentState?.push(MaterialPageRoute<void>(builder: (_) => page()));
  }

  @override
  Widget build(BuildContext context) {
    final st = _st;
    final sp = st.speakers;
    final nowPlaying = st.running &&
        st.role != MeshRole.coordinator &&
        (sp.playing || sp.paused) &&
        sp.hasTrack &&
        widget.engine.speakersOpen == 0;
    final banner = widget.engine.chatOpen == 0 ? _banner : null;
    Widget body = widget.child;
    if (banner != null) {
      body = Stack(children: [
        body,
        Positioned(
          left: 8,
          right: 8,
          top: 0,
          child: SafeArea(
            child: _ChatBanner(
              item: banner,
              onOpen: () => _open(() => ChatScreen(engine: widget.engine)),
              onClose: () => setState(() => _banner = null),
            ),
          ),
        ),
      ]);
    }
    if (st.inUse.isNotEmpty) {
      body = Column(children: [
        SafeArea(bottom: false, child: InUseBanner(st.inUse)),
        // The bar already covers the status bar area: the screen below shouldn't pad for it again.
        Expanded(child: MediaQuery.removePadding(context: context, removeTop: true, child: body)),
      ]);
    }
    if (nowPlaying) {
      body = Column(children: [
        Expanded(child: MediaQuery.removePadding(context: context, removeBottom: true, child: body)),
        _NowPlaying(
          sp: sp,
          onOpen: () => _open(() => SpeakersScreen(engine: widget.engine, initial: st)),
          onMute: () => widget.engine.speakerMute(!sp.muted),
        ),
      ]);
    }
    return body;
  }
}

class _ChatBanner extends StatelessWidget {
  const _ChatBanner({required this.item, required this.onOpen, required this.onClose});

  final ChatItem item;
  final VoidCallback onOpen;
  final VoidCallback onClose;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final preview = item.text ?? (item.fileName != null ? 'Shared ${item.fileName}' : 'Shared a file');
    return Semantics(
      liveRegion: true,
      child: Material(
        elevation: 6,
        color: s.surfaceContainerHigh,
        borderRadius: BorderRadius.circular(16),
        child: InkWell(
          borderRadius: BorderRadius.circular(16),
          onTap: onOpen,
          child: Padding(
            padding: const EdgeInsets.fromLTRB(14, 10, 4, 10),
            child: Row(children: [
              Icon(Icons.forum_rounded, color: s.primary),
              const SizedBox(width: 12),
              Expanded(
                child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                  Text('${item.from} · group chat', style: text.labelMedium?.copyWith(color: s.onSurfaceVariant)),
                  Text(preview, style: text.bodyMedium, maxLines: 2, overflow: TextOverflow.ellipsis),
                ]),
              ),
              IconButton(tooltip: 'Dismiss', onPressed: onClose, icon: const Icon(Icons.close_rounded)),
            ]),
          ),
        ),
      ),
    );
  }
}

/// A slim player bar under every page while this phone follows the group's track.
class _NowPlaying extends StatelessWidget {
  const _NowPlaying({required this.sp, required this.onOpen, required this.onMute});

  final SpeakerInfo sp;
  final VoidCallback onOpen;
  final VoidCallback onMute;

  @override
  Widget build(BuildContext context) {
    final s = Theme.of(context).colorScheme;
    final text = Theme.of(context).textTheme;
    final total = sp.trackMs <= 0 ? 1 : sp.trackMs;
    return Material(
      color: s.surfaceContainerHighest,
      child: InkWell(
        onTap: onOpen,
        child: SafeArea(
          top: false,
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            LinearProgressIndicator(value: (sp.positionMs / total).clamp(0.0, 1.0), minHeight: 2),
            Padding(
              padding: const EdgeInsets.fromLTRB(kPagePadding, 6, 4, 6),
              child: Row(children: [
                Icon(sp.paused ? Icons.pause_circle_rounded : Icons.graphic_eq_rounded, color: s.primary),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, mainAxisSize: MainAxisSize.min, children: [
                    Text(
                      sp.paused ? 'Paused by the coordinator' : 'Playing in sync with the group',
                      style: text.labelMedium?.copyWith(color: s.onSurfaceVariant),
                    ),
                    Text(sp.trackName ?? '', style: text.bodyMedium, maxLines: 1, overflow: TextOverflow.ellipsis),
                  ]),
                ),
                IconButton(
                  tooltip: sp.muted ? 'Unmute this phone' : 'Mute this phone',
                  onPressed: onMute,
                  icon: Icon(sp.muted ? Icons.volume_off_rounded : Icons.volume_up_rounded),
                ),
              ]),
            ),
          ]),
        ),
      ),
    );
  }
}
