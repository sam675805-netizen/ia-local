import json, time, urllib.request, sys

URL = "http://10.0.2.2:8765/v1/chat/completions"
cuerpo = json.dumps({
    "model": "local",
    "messages": [{"role": "user", "content": "Di en una frase quien eres."}],
    "max_tokens": 64,
    "stream": False,
}).encode("utf-8")

for intento in range(60):
    try:
        req = urllib.request.Request(URL, data=cuerpo,
                                     headers={"Content-Type": "application/json"})
        t0 = time.time()
        with urllib.request.urlopen(req, timeout=600) as r:
            d = json.load(r)
        seg = time.time() - t0
        txt = d["choices"][0]["message"]["content"].strip().replace("\n", " ")
        print("PRUEBA_OK segundos=%.1f respuesta=%s" % (seg, txt), flush=True)
        sys.exit(0)
    except Exception as e:
        if intento % 5 == 0:
            print("PRUEBA_ESPERA %s" % e, flush=True)
        time.sleep(3)

print("PRUEBA_FALLO el invitado no alcanzo el modelo en 10.0.2.2:8765", flush=True)
