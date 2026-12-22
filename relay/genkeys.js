// node genkeys.js 100  -> додає 100 нових ключів у keys.json і друкує їх (для наліпок/QR)
const fs = require('fs');
const crypto = require('crypto');
const n = parseInt(process.argv[2] || '1', 10);
const file = process.env.KEYS_FILE || './keys.json';
const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'; // без схожих символів
const make = () => Array.from(crypto.randomBytes(20), (b) => alphabet[b % alphabet.length]).join('');
let keys = [];
try { keys = JSON.parse(fs.readFileSync(file, 'utf8')); } catch {}
const fresh = Array.from({ length: n }, make);
fs.writeFileSync(file, JSON.stringify(keys.concat(fresh), null, 1));
console.log(fresh.join('\n'));
