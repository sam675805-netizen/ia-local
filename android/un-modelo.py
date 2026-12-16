"""Deja la pagina con un solo modelo, para los APK de una sola prueba.

Uso:  python3 un-modelo.py <grande|chico> <carpeta assets del proyecto>

- quita del selector la opcion del otro modelo (index.html)
- deja solo el modelo pedido en el mapa MODELOS y lo fija como el activo (app.js)

Asi la app no puede intentar cargar un modelo que no viaja dentro del APK.
"""
import os
import re
import sys

CLAVES = {
    'grande': {'carpeta': 'Qwen3-1.7B', 'nombre': 'Qwen3 1.7B', 'peso': '1,4 GB'},
    'chico': {'carpeta': 'Qwen3-0.6B', 'nombre': 'Qwen3 0.6B', 'peso': '570 MB'},
}


def main():
    if len(sys.argv) != 3:
        sys.exit('uso: un-modelo.py <grande|chico> <carpeta assets>')
    clave = sys.argv[1].strip().lower()
    if clave not in CLAVES:
        sys.exit('modelo desconocido: %s (validos: %s)' % (clave, ', '.join(CLAVES)))
    otro = 'chico' if clave == 'grande' else 'grande'
    base = sys.argv[2]

    d = CLAVES[clave]
    entrada = "{ carpeta: '%s', nombre: '%s', peso: '%s' }" % (d['carpeta'], d['nombre'], d['peso'])

    # app.js: un solo modelo en el mapa y fijado como activo
    p = os.path.join(base, 'app.js')
    s = open(p, encoding='utf-8').read()
    s2 = re.sub(r'const MODELOS = \{.*?\n\};', 'const MODELOS = {\n  %s: %s\n};' % (clave, entrada), s, count=1, flags=re.S)
    if s2 == s:
        sys.exit('no encontre el mapa MODELOS en app.js')
    s = s2
    s2 = re.sub(r"const cual = \(guardado && MODELOS\[guardado\]\) \? guardado : '\w+';",
                "const cual = '%s';" % clave, s, count=1)
    if s2 == s:
        sys.exit('no encontre la eleccion del modelo en app.js')
    open(p, 'w', encoding='utf-8').write(s2)
    print('app.js: solo %s' % clave)

    # index.html: fuera la opcion del otro modelo
    p = os.path.join(base, 'index.html')
    s = open(p, encoding='utf-8').read()
    antes = s
    s = re.sub(r'\n\s*<option value="%s">[^<]*</option>' % otro, '', s, count=1)
    if s == antes:
        sys.exit('no encontre la opcion del otro modelo en index.html')
    open(p, 'w', encoding='utf-8').write(s)
    print('index.html: sin la opcion de %s' % otro)


if __name__ == '__main__':
    main()
