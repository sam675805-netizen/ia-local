/* IA local: dos modelos dentro de la app, uno activo a la vez.
   Sin internet, sin cuenta y sin servicios de pago: los archivos del modelo y el
   motor (ONNX Runtime Web en WebAssembly) viajan dentro del APK.

   El motor NO corre aquí: corre en trabajador.js, en un hilo aparte, para que la
   pantalla siga respondiendo mientras carga el modelo y mientras escribe.

   Cambiar de modelo guarda la elección y RECARGA la página: es la única forma
   segura de que Android recupere la memoria del modelo anterior. Nunca hay dos
   modelos en memoria. */

const MODELOS = {
  grande: { carpeta: 'Qwen3-1.7B', nombre: 'Qwen3 1.7B', peso: '1,4 GB' },
  chico:  { carpeta: 'Qwen3-0.6B', nombre: 'Qwen3 0.6B', peso: '570 MB' }
};
const CLAVE = 'mc_ia_modelo';
const guardado = localStorage.getItem(CLAVE);
const cual = (guardado && MODELOS[guardado]) ? guardado : 'grande';
const MODELO = MODELOS[cual];

const estado = document.getElementById('estado');
const hilo = document.getElementById('hilo');
const caja = document.getElementById('texto');
const boton = document.getElementById('enviar');
const selector = document.getElementById('modelo');
selector.value = cual;
selector.onchange = () => {
  localStorage.setItem(CLAVE, selector.value);
  location.reload();
};

const historial = [{ role: 'system', content: 'Eres un asistente breve y claro. Responde en español, en dos frases como mucho.' }];
let listo = false;
let fallo = false;
let burbuja = null;

function pinta(clase, texto) {
  const d = document.createElement('div');
  d.className = 'm ' + clase;
  d.textContent = texto;
  hilo.appendChild(d);
  hilo.scrollTop = hilo.scrollHeight;
  return d;
}

const trabajador = new Worker('./trabajador.js', { type: 'module' });

trabajador.onmessage = (ev) => {
  const m = ev.data || {};
  if (m.tipo === 'progreso') {
    if (fallo) return;
    estado.textContent = 'cargando ' + MODELO.nombre + '… ' + m.pct + '%';
  } else if (m.tipo === 'listo') {
    listo = true;
    estado.textContent = MODELO.nombre + ' listo · cargado en ' + m.seg.toFixed(1) + ' s · hilos: ' + m.hilos;
    boton.disabled = false;
    window.__iaLista = true;
  } else if (m.tipo === 'trozo') {
    if (burbuja) {
      burbuja.textContent += m.texto;
      hilo.scrollTop = hilo.scrollHeight;
    }
  } else if (m.tipo === 'fin') {
    historial.push({ role: 'assistant', content: m.texto });
    estado.textContent = MODELO.nombre + ' · ' + (m.tokens / m.seg).toFixed(1) + ' palabras/s en este equipo';
    window.__iaUltimo = { texto: m.texto, tokens: m.tokens, seg: m.seg };
    boton.disabled = false;
    burbuja = null;
  } else if (m.tipo === 'error') {
    fallo = true;
    window.__iaError = m.texto;
    estado.textContent = 'Error: ' + m.texto;
    if (burbuja) burbuja.textContent = 'No pude responder: ' + m.texto;
    boton.disabled = false;
    burbuja = null;
  }
};

trabajador.onerror = (e) => {
  window.__iaError = (e && e.message) ? e.message : 'fallo del hilo del motor';
  estado.textContent = 'Error: ' + window.__iaError;
};

estado.textContent = 'cargando ' + MODELO.nombre + ' (' + MODELO.peso + ')… la primera vez tarda';
trabajador.postMessage({ tipo: 'cargar', carpeta: MODELO.carpeta });

boton.onclick = () => {
  const t = caja.value.trim();
  if (!t || !listo) return;
  caja.value = '';
  pinta('yo', t);
  historial.push({ role: 'user', content: t });
  burbuja = pinta('ia', '');
  boton.disabled = true;
  trabajador.postMessage({ tipo: 'preguntar', historial: historial });
};
caja.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); boton.click(); }
});
