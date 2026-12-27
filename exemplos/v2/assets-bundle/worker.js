self.onmessage = (e) => { self.postMessage({ dobro: e.data * 2, isolated: self.crossOriginIsolated }); };
