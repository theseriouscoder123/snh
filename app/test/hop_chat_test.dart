import 'package:devicemesh/engine/jobs.dart';
import 'package:devicemesh/engine/join_qr.dart';
import 'package:devicemesh/engine/mesh_engine.dart';
import 'package:devicemesh/engine/models.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  test('multi-hop reach and chat parse from the engine snapshot', () {
    final s = MeshState.fromJson({
      'role': 'COORDINATOR',
      'hop': {
        'extendedRange': true,
        'neighbours': ['Sim-Fast'],
        'forwarded': 3,
        'reachable': [
          {'name': 'Sim-Fast', 'hops': 1, 'via': 'Sim-Fast', 'role': 'worker', 'ageS': 1.5},
          {'name': 'Sim-Far', 'hops': 2, 'via': 'Sim-Fast', 'role': 'relay'},
        ],
      },
      'chat': [
        {'id': 'a', 'from': 'Sim-Far', 'kind': 'chat', 'hops': 2, 'mine': false, 'text': 'hello', 'path': ['Sim-Far', 'Sim-Fast']},
        {
          'id': 'b', 'from': 'Pixel', 'kind': 'file', 'hops': 0, 'mine': true, 'path': ['Pixel'],
          'file': {'name': 'map.jpg', 'mime': 'image/jpeg', 'size': 20480, 'path': '/data/chat/b-map.jpg'},
        },
      ],
    });
    expect(s.hop.extendedRange, isTrue);
    expect(s.hop.forwarded, 3);
    expect(s.hop.reachable.last.hops, 2);
    expect(s.hop.reachable.last.via, 'Sim-Fast');
    expect(s.hop.reachable.last.role, 'relay');
    expect(s.chat.first.text, 'hello');
    expect(s.chat.first.path, ['Sim-Far', 'Sim-Fast']);
    expect(s.chat.first.isFile, isFalse);
    expect(s.chat.last.isFile, isTrue);
    expect(s.chat.last.fileName, 'map.jpg');
    expect(s.chat.last.fileSize, 20480);
  });

  test('a snapshot without multi-hop has empty defaults', () {
    final s = MeshState.fromJson({'role': 'WORKER'});
    expect(s.hop.extendedRange, isFalse);
    expect(s.hop.reachable, isEmpty);
    expect(s.chat, isEmpty);
  });

  test('the join QR carries the extended-range flag', () {
    final on = JoinQr.parse(const JoinQr('482913', 'Pixel', extendedRange: true).encode())!;
    expect(on.extendedRange, isTrue);
    final off = JoinQr.parse(const JoinQr('482913', 'Pixel').encode())!;
    expect(off.extendedRange, isFalse);
    expect(const JoinQr('482913', 'Pixel').encode(), isNot(contains('range')));
  });

  test('the searchable PDF event parses', () {
    final e = JobEvent.fromMap({
      'type': 'docpdf', 'jobId': 'j1', 'pdf': '/x/scan.pdf', 'txt': '/x/scan.txt', 'pages': 3, 'words': 412,
      'failed': 0, 'ocrMs': 2100, 'totalMs': 5400, 'kb': 900, 'thisPhoneOnly': false, 'phones': 3, 'preview': 'Invoice',
    });
    expect(e, isA<DocPdfReady>());
    final p = e! as DocPdfReady;
    expect([p.pages, p.words, p.phones], [3, 412, 3]);
    expect(p.pdf, endsWith('.pdf'));
  });

  test('synced speakers state parses', () {
    final s = MeshState.fromJson({
      'speakers': {
        'state': 'playing', 'synced': true, 'playing': true, 'errorMs': -7, 'syncBoundMs': 11, 'seeks': 2,
        'track': {'id': 'a1', 'name': 'Metronome (120 bpm)', 'durationMs': 30000, 'from': 'Pixel'},
        'phones': [
          {'name': 'A31', 'state': 'playing', 'errorMs': 18, 'syncBoundMs': 20, 'ageS': 0.5},
        ],
      },
    });
    final sp = s.speakers;
    expect(sp.hasTrack, isTrue);
    expect([sp.trackMs, sp.errorMs, sp.syncBoundMs, sp.seeks], [30000, -7, 11, 2]);
    expect(sp.phones.single.errorMs, 18);
    expect(MeshState.fromJson({}).speakers.hasTrack, isFalse);
  });

  test('synced speakers state parses', () {
    final s = MeshState.fromJson({
      'speakers': {
        'state': 'playing', 'synced': true, 'playing': true, 'errorMs': -7, 'syncBoundMs': 11, 'seeks': 2,
        'track': {'id': 'a1', 'name': 'Metronome (120 bpm)', 'durationMs': 30000, 'from': 'Pixel'},
        'phones': [
          {'name': 'A31', 'state': 'playing', 'errorMs': 18, 'syncBoundMs': 20, 'ageS': 0.5},
        ],
      },
    });
    final sp = s.speakers;
    expect(sp.hasTrack, isTrue);
    expect([sp.trackMs, sp.errorMs, sp.syncBoundMs, sp.seeks], [30000, -7, 11, 2]);
    expect(sp.phones.single.errorMs, 18);
    expect(MeshState.fromJson({}).speakers.hasTrack, isFalse);
  });

  test('player state, mesh-closed reason and unread chat count', () {
    final s = MeshState.fromJson({
      'role': null,
      'ended': 'closed',
      'speakers': {'paused': true, 'positionMs': 4200, 'repeat': true, 'muted': true},
    });
    expect(s.running, isFalse);
    expect(s.ended, 'closed');
    expect([s.speakers.paused, s.speakers.positionMs, s.speakers.repeat, s.speakers.muted], [true, 4200, true, true]);
    expect(MeshState.fromJson({}).ended, isNull);

    Map<String, dynamic> msg(String id, bool mine) => {'id': id, 'from': mine ? 'Me' : 'B', 'mine': mine, 'hops': 1, 'text': 'x'};
    MeshState chat(List<Map<String, dynamic>> items) => MeshState.fromJson({'role': 'WORKER', 'chat': items});
    final engine = MeshEngine();
    expect(engine.unreadChat(chat([msg('1', false), msg('2', true), msg('3', false)])), 2);
    engine.chatOpen++; // the chat screen is open: everything there counts as seen
    expect(engine.unreadChat(chat([msg('1', false), msg('2', true), msg('3', false)])), 0);
    engine.chatOpen--;
    expect(engine.unreadChat(chat([msg('1', false), msg('2', true), msg('3', false), msg('4', false)])), 1);
    expect(engine.unreadChat(chat([])), 0, reason: 'a new session starts with nothing unread');
  });
}
