#!/usr/bin/env python3
"""Puts the pictures the walks through the app take (ADR 0016) into the user manual, in place of the comments that say
where each goes. Which is which is in pictures.tsv.

    python3 manual/pictures.py --run 51604392605    of a run of the Android workflow, downloaded with gh
    python3 manual/pictures.py FOLDER               of a folder its walk-screenshots were unpacked into

Run again, it brings those that are there up to date. Needs Pillow (pip install pillow) to make them small. Look at each
before it is committed: nobody has checked what is on them."""
import pathlib, re, subprocess, sys, tempfile

HERE = pathlib.Path(__file__).resolve().parent
# Which of the walks' looks each language's pictures are of.
LOOKS = {"zh": "zh-dark", "en": "en-light"}
WIDTH = 540


def table(text):
    rows = (line.split("\t") for line in text.splitlines() if line and not line.startswith("#"))
    return {name: walk for name, walk in rows}


def found(folder, look, walk):
    """The newest of the walk's pictures of that name: <look>/<Class.test>/<nn>-<name>.png, in whichever artifact."""
    test, name = walk.split("/")
    there = [p for p in folder.glob(f"**/{look}/{test}/*.png") if re.fullmatch(r"\d+-" + re.escape(name), p.stem)]
    return max(there, key=lambda p: p.stat().st_mtime, default=None)


def placed(text, name):
    """The page with picture [name] in place of the comment that keeps its place."""
    comment = re.compile(r"<!-- (?:截图|Screenshot) " + re.escape(name) + r"(?:：|: )(.*?) -->")
    return comment.sub(lambda m: f"![{m[1]}](pic/{name}.webp)", text)


def put(folder, manual):
    missing = []
    for language, look in LOOKS.items():
        for name, walk in table((HERE / "pictures.tsv").read_text(encoding="utf-8")).items():
            picture = found(folder, look, walk)
            if picture is None:
                missing.append(f"{language}: {name} ({look}/{walk})")
                continue
            to = manual / language / "pic" / f"{name}.webp"
            to.parent.mkdir(exist_ok=True)
            small(picture, to)
            for page in sorted((manual / language).glob("*.md")):
                before = page.read_text(encoding="utf-8")
                after = placed(before, name)
                if after != before:
                    page.write_text(after, encoding="utf-8")
    return missing


def small(picture, to):
    from PIL import Image
    with Image.open(picture) as image:
        image = image.convert("RGB")
        width = min(WIDTH, image.width)
        image.resize((width, round(image.height * width / image.width)), Image.LANCZOS).save(to, quality=80, method=6)


def main(args):
    if len(args) == 2 and args[0] == "--run":
        with tempfile.TemporaryDirectory() as folder:
            subprocess.run(["gh", "run", "download", args[1], "-R", "GeoCrew-Dev/GeoCrew", "-p", "walk-screenshots-*", "-D", folder], check=True)
            missing = put(pathlib.Path(folder), HERE)
    elif len(args) == 1 and pathlib.Path(args[0]).is_dir():
        missing = put(pathlib.Path(args[0]), HERE)
    else:
        sys.exit(__doc__)
    for m in missing:
        print("no picture of", m)
    print("done: look at every picture in manual/*/pic before committing it")
    return 1 if missing else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
