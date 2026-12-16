import sys, zipfile, shutil, os

base, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
shutil.copyfile(base, out)
with zipfile.ZipFile(out, "a", zipfile.ZIP_DEFLATED) as z:
    # 已在包内的同名条目先删掉
    names = z.namelist()
    if "classes.dex" in names:
        raise SystemExit("base.apk 里已经存在 classes.dex")
    z.write(dex, "classes.dex")
with zipfile.ZipFile(out) as z:
    print("entries:", len(z.namelist()))
    print("classes.dex size:", z.getinfo("classes.dex").file_size)