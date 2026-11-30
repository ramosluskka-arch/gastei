/* Embaralha (minifica) o JavaScript do index.html só na cópia que vai dentro do APK.
   O arquivo do repositório continua legível. Uso: node tools/embaralhar.js entrada.html saida.html */
const fs = require("fs");
const { minify } = require(require.resolve("terser", { paths: [process.cwd(), __dirname] }));
(async () => {
  const [inp, out] = process.argv.slice(2);
  let html = fs.readFileSync(inp, "utf8");
  const re = /<script>([\s\S]*?)<\/script>/g;
  const parts = [];
  let m, last = 0, antes = 0, depois = 0;
  while ((m = re.exec(html))) {
    const r = await minify(m[1], { ecma: 2017, compress: { passes: 2, drop_debugger: true }, mangle: true, format: { comments: false } });
    if (!r.code) throw new Error("falhou ao embaralhar um script");
    antes += m[1].length; depois += r.code.length;
    parts.push(html.slice(last, m.index), "<script>" + r.code + "</script>");
    last = m.index + m[0].length;
  }
  parts.push(html.slice(last));
  fs.writeFileSync(out, parts.join(""));
  console.log("JavaScript embaralhado: " + Math.round(antes / 1024) + " KB -> " + Math.round(depois / 1024) + " KB");
})().catch(e => { console.error(e); process.exit(1); });
