#!/usr/bin/env python3
"""
Calcula la version de la app que compila GitHub Actions, para que cada cambio
llegue a la app sin tener que subir el numero a mano.

- Publicacion (cambio unido a main): la siguiente a la ultima publicada
  (2.2 -> 2.3 -> 2.4 ...). Si en app/build.gradle.kts se puso una version mayor
  (p. ej. 3.0), se usa esa.
- Prueba (pull request): la ultima publicada + ".<numero de ejecucion>"
  (p. ej. 2.2.31). Se instala encima de la version actual y la proxima
  publicacion (2.3) la reemplaza sin problema.

El versionCode (el numero interno que Android exige que siempre suba) es
1000 + numero de ejecucion del flujo, que GitHub siempre incrementa.

Imprime lineas "name=..." y "code=..." para $GITHUB_OUTPUT.
"""

import argparse
import re


def parse(version: str) -> list[int]:
    version = version.strip().lstrip("vV")
    out = []
    for part in re.split(r"[.\-_]", version):
        digits = re.match(r"\d+", part)
        if digits:
            out.append(int(digits.group()))
    return out


def is_newer(a: str, b: str) -> bool:
    """True si a > b (misma regla que VersionUtils.isNewer de la app)."""
    pa, pb = parse(a), parse(b)
    for i in range(max(len(pa), len(pb))):
        x = pa[i] if i < len(pa) else 0
        y = pb[i] if i < len(pb) else 0
        if x != y:
            return x > y
    return False


def bump(version: str) -> str:
    parts = parse(version) or [1, 0]
    if len(parts) == 1:
        parts.append(0)
    parts[-1] += 1
    return ".".join(str(p) for p in parts)


def compute(base: str, latest: str, mode: str, run: int) -> tuple[str, int]:
    latest = ".".join(str(p) for p in parse(latest)) if parse(latest) else ""
    base = ".".join(str(p) for p in parse(base)) or "1.0"
    if mode == "test":
        name = f"{latest or base}.{run}"
    elif not latest or is_newer(base, latest):
        name = base
    else:
        name = bump(latest)
    return name, 1000 + run


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", required=True, help="versionName de app/build.gradle.kts")
    ap.add_argument("--latest", default="", help="tag de la ultima publicacion (p. ej. v2.2)")
    ap.add_argument("--mode", choices=["release", "test"], required=True)
    ap.add_argument("--run", type=int, required=True, help="github.run_number")
    args = ap.parse_args()
    name, code = compute(args.base, args.latest, args.mode, args.run)
    print(f"name={name}")
    print(f"code={code}")


if __name__ == "__main__":
    main()
