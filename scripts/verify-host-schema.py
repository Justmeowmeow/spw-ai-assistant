"""Validate Aura's literal SQL against Room DDL in an explicitly supplied host archive.

Uses an in-memory synthetic SQLite database; never opens SPW user databases.
Structural/query coverage is not a substitute for native transaction and UI validation.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import struct
import zipfile


def utf8_constants(data):
    count = struct.unpack_from('>H', data, 8)[0]
    position, index = 10, 1
    while index < count:
        tag = data[position]
        position += 1
        if tag == 1:
            length = struct.unpack_from('>H', data, position)[0]
            position += 2
            yield data[position:position + length].decode('utf-8', errors='replace')
            position += length
        elif tag in (3, 4, 9, 10, 11, 12, 17, 18):
            position += 4
        elif tag in (5, 6):
            position += 8
            index += 1
        elif tag in (7, 8, 16, 19, 20):
            position += 2
        elif tag == 15:
            position += 3
        else:
            raise ValueError(f'Unsupported class constant tag {tag}')
        index += 1


def host_ddl(archive):
    with zipfile.ZipFile(archive) as host:
        owners = [name for name in host.namelist() if
                  name.startswith('com/xuncorp/voxzen/data/AppDatabase_Impl') and name.endswith('.class')]
        ddl = {value for name in owners for value in utf8_constants(host.read(name))
               if value.startswith(('CREATE TABLE', 'CREATE INDEX', 'CREATE UNIQUE INDEX'))}
    if not ddl:
        raise ValueError('No Room DDL found; schema has not been verified')
    return sorted(ddl, key=lambda value: (not value.startswith('CREATE TABLE'), value))


def source_queries(root):
    queries = []
    for path in sorted((root / 'src/main/kotlin').rglob('*.kt')):
        text = path.read_text(encoding='utf-8')
        for match in re.finditer(r'"""(.*?)"""|"((?:SELECT|UPDATE|DELETE|INSERT) [^"\n]*)"', text, re.S):
            value = (match.group(1) or match.group(2)).strip()
            if value.startswith(('SELECT ', 'UPDATE ', 'DELETE ', 'INSERT ')):
                queries.append(' '.join(value.split()))
    if not queries:
        raise ValueError('No source SQL found')
    return list(dict.fromkeys(queries))


def database(ddl):
    db = sqlite3.connect(':memory:')
    for statement in ddl:
        db.execute(statement)
    return db


def insert(db, table, **values):
    row = {}
    for _, name, kind, required, default, _ in db.execute(f'PRAGMA table_info({table})'):
        if required and default is None:
            row[name] = '' if kind == 'TEXT' else b'' if kind == 'BLOB' else 0
    row.update(values)
    columns = ','.join(f'`{name}`' for name in row)
    db.execute(f'INSERT INTO {table} ({columns}) VALUES ({",".join("?" for _ in row)})', list(row.values()))


def verify(ddl, queries):
    with database(ddl) as db:
        for query in queries:
            db.execute('EXPLAIN ' + query, [None] * query.count('?')).fetchall()
        insert(db, 'Track', id='a', path='C:/Synthetic/a.flac', title='A', isFavorite=0)
        insert(db, 'Track', id='b', path='C:/Synthetic/b.flac', title='B', isFavorite=0)
        insert(db, 'SyncTrack', id='same', scopeId='one', syncId='one', playbackTrackId='a', primaryTrackId='a', isFavorite=0)
        insert(db, 'SyncTrack', id='other', scopeId='two', syncId='two', playbackTrackId='b', primaryTrackId='b', isFavorite=0)
        insert(db, 'Playlist', id='p', title='Synthetic')
        insert(db, 'PlaylistTrack', playlistId='p', syncTrackId='same', scopeId='one', syncId='active', isRemoved=0)
        insert(db, 'PlaylistTrack', playlistId='p', syncTrackId='other', scopeId='two', syncId='removed', isRemoved=1)
        insert(db, 'PlaylistTrack', playlistId='scope-mismatch', syncTrackId='same', scopeId='two', syncId='mismatch', isRemoved=0)
        playlist = next(q for q in queries if q.startswith('SELECT T.id'))
        assert [row[0] for row in db.execute(playlist, ['p'])] == ['a'], 'Scope/removed playlist filter failed'
        assert db.execute(playlist, ['scope-mismatch']).fetchall() == [], 'Scope mismatch must not bind a track'
        relocate = next(q for q in queries if q.startswith('UPDATE Track SET path'))
        db.execute(relocate, ['C:/Synthetic/new.flac', 'a', 'wrong-old-path'])
        assert db.execute('SELECT path FROM Track WHERE id="a"').fetchone()[0] == 'C:/Synthetic/a.flac'
        db.execute(relocate, ['C:/Synthetic/new.flac', 'a', 'C:/Synthetic/a.flac'])
        assert db.execute('SELECT path FROM Track WHERE id="a"').fetchone()[0] == 'C:/Synthetic/new.flac'
        favorite = next(q for q in queries if q.startswith('UPDATE SyncTrack SET isFavorite'))
        db.execute(favorite, [1, 'a', 'a'])
        assert dict(db.execute('SELECT scopeId,isFavorite FROM SyncTrack')) == {'one': 1, 'two': 0}
    # 负例证明漏列不会被“空库无结果”掩盖。
    with database(ddl) as db:
        db.execute('ALTER TABLE Track RENAME COLUMN sampleRate TO missingSampleRate')
        query = next(q for q in queries if q.startswith('SELECT sampleRate'))
        try:
            db.execute('EXPLAIN ' + query, [None] * query.count('?'))
        except sqlite3.OperationalError:
            pass
        else:
            raise AssertionError('Missing schema column was not detected')
    with database(ddl) as db:
        db.execute('ALTER TABLE Folder RENAME COLUMN customName TO missingCustomName')
        query = next(q for q in queries if q.startswith('SELECT vri, addedTime'))
        try:
            db.execute('EXPLAIN ' + query)
        except sqlite3.OperationalError:
            pass
        else:
            raise AssertionError('Missing Folder column was not detected')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--host', type=Path, required=True)
    args = parser.parse_args()
    ddl = host_ddl(args.host)
    queries = source_queries(Path(__file__).resolve().parents[1])
    verify(ddl, queries)
    with args.host.open('rb') as archive:
        digest = hashlib.file_digest(archive, 'sha256').hexdigest()
    print(json.dumps({'result': 'PASS', 'archiveSha256': digest,
                      'roomStatements': len(ddl), 'sourceQueries': len(queries),
                      'syntheticChecks': ['scope join', 'removed filter', 'guarded relocation', 'favorite identity', 'missing column rejected', 'missing Folder column rejected']}, indent=2))


if __name__ == '__main__':
    main()
