#!/usr/bin/env python3
"""Assemble the Unreleased changelog from CHANGELOG.md and changelog.d/ fragments."""
import argparse
import datetime
import re
import sys
from pathlib import Path

FRAGMENT_DIR = 'changelog.d'
PLACEHOLDER = '- _No changes yet._'
SECTION_ORDER = ['Breaking', 'Added', 'Changed', 'Deprecated', 'Removed/Deprecated', 'Removed', 'Fixed', 'Security']
UNRELEASED = re.compile(r'^##[ \t]+\[?Unreleased\]?[ \t]*\n')
SECTION = re.compile(r'^ {0,3}###[ \t]+(.+?)(?:[ \t]+#+)?[ \t]*$')
TOP_HEADING = re.compile(r'^ {0,3}#{1,2}(?:[ \t]|$)')
FENCE = re.compile(r'^( *)(`{3,}(?!.*`)|~{3,})')
LIST_ITEM = re.compile(r'^( *(?:[-*+]|\d+[.)]))( +)')
THEMATIC_BREAK = re.compile(r'^ {0,3}([-*_])(?:[ \t]*\1){2,}[ \t]*$')


class ChangelogError(Exception):
    pass


def section_key(title):
    return title.rstrip(':').strip().casefold()


def parse(text, source, allow_unsectioned):
    """Split text into (title, body) pairs; title None holds lines before the first ### heading."""
    sections, title, lines, fence, fence_base, levels, comment = [], None, [], None, 0, [], False
    for line in text.splitlines():
        marker = FENCE.match(line)
        if fence is not None:
            if marker and len(marker.group(1)) - fence_base <= 3 and marker.group(2)[0] == fence[0] \
                    and len(marker.group(2)) >= len(fence) \
                    and not line[marker.end():].strip(' \t'):
                fence = None
            lines.append(line)
            continue
        indent = len(line) - len(line.lstrip())
        if comment:
            comment = '-->' not in line
            lines.append(line)
            continue
        if line.lstrip().startswith('<!--') and indent - max((l for l in levels if l <= indent), default=0) <= 3:
            if levels and indent < levels[0]:
                levels = []
            comment = '-->' not in line[line.index('<!--') + 4:]
            lines.append(line)
            continue
        container = levels[0] if levels else 0
        item = None if THEMATIC_BREAK.match(line) else LIST_ITEM.match(line)
        if item:
            content = len(item.group(1)) + (len(item.group(2)) if len(item.group(2)) <= 4 else 1)
            opener = FENCE.match(line[item.end():]) if len(item.group(2)) <= 4 else None
            if container and indent >= container:
                while len(levels) > 1 and indent < levels[-1]:
                    levels.pop()
                if indent - levels[-1] >= 4:
                    lines.append(line)
                    continue
                levels.append(content)
                if opener:
                    fence, fence_base = opener.group(2), content
                lines.append(line)
                continue
            levels = [content]
            if opener:
                fence, fence_base = opener.group(2), content
                lines.append(line)
                continue
        elif line.strip() and indent < container:
            levels = []
        elif container and line.strip():
            while len(levels) > 1 and indent < levels[-1]:
                levels.pop()
            if marker and 0 <= len(marker.group(1)) - levels[-1] <= 3:
                fence, fence_base = marker.group(2), levels[-1]
            lines.append(line)
            continue
        container = levels[0] if levels else 0
        if marker and (len(marker.group(1)) <= 3 or 0 <= len(marker.group(1)) - container <= 3):
            fence, fence_base = marker.group(2), 0
            lines.append(line)
            continue
        if TOP_HEADING.match(line):
            raise ChangelogError(f'{source}: use ### section headings only, found "{line.strip()}"')
        match = SECTION.match(line)
        if match:
            sections.append((title, lines))
            title, lines = match.group(1), []
        else:
            lines.append(line)
    if fence is not None:
        raise ChangelogError(f'{source}: close the {fence} code fence')
    if comment:
        raise ChangelogError(f'{source}: close the <!-- HTML comment')
    sections.append((title, lines))
    parsed = []
    for title, body in sections:
        body = '\n'.join(body).strip()
        if title is None and body == PLACEHOLDER:
            body = ''
        if title is None and body and not allow_unsectioned:
            raise ChangelogError(f'{source}: entries must follow a ### heading such as "### Fixed"')
        if body:
            parsed.append((title, body))
    return parsed


def unreleased_body(root):
    path = root / 'CHANGELOG.md'
    text = path.read_text(encoding='utf-8')
    match = UNRELEASED.match(text)
    if not match:
        raise ChangelogError('CHANGELOG.md must start with the Unreleased section')
    return text[match.end():]


def fragments(root):
    directory = root / FRAGMENT_DIR
    if not directory.is_dir():
        return []
    return sorted(p for p in directory.glob('*.md') if p.name != 'README.md')


def render(root):
    entries = parse(unreleased_body(root), 'CHANGELOG.md', allow_unsectioned=True)
    for fragment in fragments(root):
        parsed = parse(fragment.read_text(encoding='utf-8'), f'{FRAGMENT_DIR}/{fragment.name}', allow_unsectioned=False)
        if not parsed:
            raise ChangelogError(f'{FRAGMENT_DIR}/{fragment.name}: fragment is empty')
        entries.extend(parsed)

    merged, titles = {}, {}
    for title, body in entries:
        key = None if title is None else section_key(title)
        titles.setdefault(key, title)
        merged.setdefault(key, []).append(body)

    order = [section_key(t) for t in SECTION_ORDER]
    keys = sorted(merged, key=lambda k: (-1 if k is None else order.index(k) if k in order else len(order)))
    blocks = []
    for key in keys:
        body = '\n'.join(merged[key])
        blocks.append(body if key is None else f'### {titles[key]}\n\n{body}')
    return '\n\n'.join(blocks)


def release(root, version, outfile):
    if outfile.exists():
        raise ChangelogError(f'release notes already exist: {outfile}')
    body = render(root) or '_No notable changes recorded._'
    today = datetime.date.today().strftime('%Y-%m-%d')
    outfile.parent.mkdir(exist_ok=True, parents=True)
    outfile.write_text(f'## {version} ({today})\n\n{body}\n', encoding='utf-8')
    (root / 'CHANGELOG.md').write_text(f'## Unreleased\n\n{PLACEHOLDER}\n', encoding='utf-8')
    for fragment in fragments(root):
        fragment.unlink()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=Path.cwd())
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('check', help='validate CHANGELOG.md and every fragment')
    commands.add_parser('render', help='print the assembled Unreleased entries')
    release_parser = commands.add_parser('release', help='write release notes, reset CHANGELOG.md, remove fragments')
    release_parser.add_argument('version')
    release_parser.add_argument('outfile', type=Path)
    args = parser.parse_args()
    try:
        if args.command == 'check':
            render(args.root)
        elif args.command == 'render':
            output = render(args.root)
            if output:
                print(output)
        else:
            outfile = args.outfile if args.outfile.is_absolute() else args.root / args.outfile
            release(args.root, args.version, outfile)
    except ChangelogError as error:
        sys.exit(f'Error: {error}')


if __name__ == '__main__':
    main()
