/* No network, no cross-app exchange. IDB serialises commands across matching tabs. */
const ActionStore = (() => {
  'use strict';

  const database = 'omniflow.actions.local-demo.v1';
  function nonce() {
    const bytes = crypto.getRandomValues(new Uint8Array(16));
    return Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('');
  }

  function openDatabase() {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open(database, 1);
      let blocked = false;
      request.onupgradeneeded = () => request.result.createObjectStore('sandbox');
      request.onerror = () => reject(request.error);
      request.onblocked = () => {
        blocked = true;
        reject(new Error('blocked'));
      };
      request.onsuccess = () => {
        if (blocked) request.result.close();
        else resolve(request.result);
      };
    });
  }

  async function connect() {
    let db;
    try {
      db = await openDatabase();
    } catch (error) {
      // Only the initial opening may fall back. A failed commit never changes backend.
      if (error.message === 'blocked' || error.name === 'VersionError') throw error;
      let memory = ActionModel.empty(nonce());
      return {
        persistent: false,
        async run(command) {
          const result = command ? ActionModel.reduce(memory, command) : {model: memory};
          memory = result.model;
          return result;
        }
      };
    }
    db.onversionchange = () => db.close();

    function run(command) {
      return new Promise((resolve, reject) => {
        const transaction = db.transaction('sandbox', 'readwrite');
        const store = transaction.objectStore('sandbox');
        const get = store.get('state');
        let result;
        let failure;
        transaction.oncomplete = () => resolve(result);
        transaction.onabort = () => reject(failure || transaction.error || new Error('aborted'));
        get.onsuccess = () => {
          try {
            const original = get.result;
            const model = original === undefined ? ActionModel.empty(nonce()) : ActionModel.validate(original);
            result = command ? ActionModel.reduce(model, command) : {model};
            if (original === undefined || result.model !== model) store.put(result.model, 'state');
          } catch (error) {
            failure = error;
            transaction.abort();
          }
        };
      });
    }
    return {persistent: true, run};
  }

  return Object.freeze({nonce, connect});
})();
