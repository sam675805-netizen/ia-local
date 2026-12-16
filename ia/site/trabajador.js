/* El motor corre aquí, en un hilo aparte, para que la pantalla no se congele
   mientras carga el modelo o mientras responde. La página solo manda la pregunta
   y recibe el texto por partes. */
import { pipeline, env, TextStreamer } from './js/transformers.min.js';

env.allowRemoteModels = false;
env.allowLocalModels = true;
env.localModelPath = './models/';
env.backends.onnx.wasm.wasmPaths = '/ort/';
env.backends.onnx.wasm.numThreads = (self.crossOriginIsolated && navigator.hardwareConcurrency)
  ? Math.min(4, navigator.hardwareConcurrency) : 1;

let generador = null;
let historial = [];

function avisar(m) { self.postMessage(m); }

async function cargar(carpeta) {
  const t0 = performance.now();
  try {
    generador = await pipeline('text-generation', carpeta, {
      dtype: 'q4f16',
      device: 'wasm',
      progress_callback: (p) => {
        if (p && p.status === 'progress' && p.total) {
          avisar({ tipo: 'progreso', pct: Math.round((p.loaded / p.total) * 100) });
        }
      }
    });
  } catch (e) {
    avisar({ tipo: 'error', texto: (e && e.message) ? e.message : String(e) });
    return;
  }
  avisar({ tipo: 'listo', seg: (performance.now() - t0) / 1000, hilos: env.backends.onnx.wasm.numThreads });
}

async function responder(historialNuevo) {
  historial = historialNuevo;
  let dicho = '';
  let tokens = 0;
  const t0 = performance.now();
  const streamer = new TextStreamer(generador.tokenizer, {
    skip_prompt: true,
    skip_special_tokens: true,
    callback_function: (t) => {
      if (!t) return;
      tokens++;
      dicho += t;
      avisar({ tipo: 'trozo', texto: t });
    }
  });
  try {
    await generador(historial, {
      max_new_tokens: 90, do_sample: true, temperature: 0.7, top_p: 0.9,
      repetition_penalty: 1.1, streamer
    });
    avisar({ tipo: 'fin', tokens: tokens, seg: (performance.now() - t0) / 1000, texto: dicho });
  } catch (e) {
    avisar({ tipo: 'error', texto: (e && e.message) ? e.message : String(e) });
  }
}

self.onmessage = (ev) => {
  const d = ev.data || {};
  if (d.tipo === 'cargar') cargar(d.carpeta);
  else if (d.tipo === 'preguntar') responder(d.historial);
};
