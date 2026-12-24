# Step 3 — osservazioni, azioni, qualità e tempi decisionali

Data: 11 novembre 2026. Decisioni procedurali e architetturali consolidate con Mattia.
Stato: step 3 concluso a livello progettuale; parametri e dettagli esecutivi da definire nello step 4. Questo documento non implementa la policy nell'app.

## 1. Perimetro e stato delle decisioni

Confermato dall'utente:

- Locale: YOLO26n 640 FP32, NPU sul Motorola. Remoto: YOLO26n 960, GPU server, payload 720p JPEG80.
- Due azioni: LOCAL e REMOTE. Nessun controllo del frame rate nella prima versione.
- Obiettivo: qualità con un prezzo esplicito dell'offload, `r = Q - lambda * I(REMOTE)`, con lambda positivo da calibrare. Nessuna penalità diretta per energia, CPU/RAM, temperatura, RTT o cambio di azione.
- Local first: prima inferenza sempre locale, anche se il soggetto parte lontano. Le decisioni successive possono passare al remoto e tornare al locale; nessun vincolo di permanenza locale iniziale non ancora concordato.
- Comportamento desiderato: locale quando sufficiente, remoto quando il miglioramento giustifica il prezzo, ritorno locale quando quel vantaggio si riduce. Non è una soglia in metri imposta né un risultato garantito prima del training.
- Le osservazioni devono precedere la decisione; le annotazioni non sono disponibili alla policy.
- Classi valutate: person, helmet, safety_vest, gloves. Safety boots esclusa.
- I risultati vecchi non devono far retrocedere la scena rappresentata sullo schermo.
- Scheduler a modalità con passaggio controllato: locale continuo, supporto locale durante l'avvio dell'offload, remoto come produttore principale una volta effettuato il passaggio, ripresa locale al ritorno. Non adottiamo lo scheduler completamente seriale proposto inizialmente.
- Al massimo una richiesta remota in volo nella prima versione, senza coda crescente di frame vecchi. Nessuna inferenza locale continua a regime remoto che renda obsolete sistematicamente le risposte del server.
- Osservazioni compatte: feature delle detection e loro storia, più età/sorgente dei risultati e contesto operativo dell'offload. Telemetria hardware ed energetica solo nei log.

Da definire nello step 4: lambda, formula/pesi definitivi di Q, aggregazione multipersona, unità/cadenza delle decisioni, condizioni esatte di handover, timeout ed errori, trattamento delle osservazioni vecchie. La direzione architetturale è approvata; questi dettagli non sono ancora congelati.

Lo step 2 è concluso come verifica tecnica e confronto esplorativo per questa coppia: 225 frame complessivi su tre video (171 train e 54 val). Non equivale ad avere completato il dataset necessario all'addestramento, né una valutazione indipendente finale. Gli altri video train restano da elaborare; il test resta sigillato.

Il confronto riguarda due configurazioni complete, non l'effetto isolato dell'acceleratore: cambiano risoluzione del modello, runtime e preprocessing. Il fatto che il 960 possa funzionare anche localmente su NPU va esplicitato nella tesi; un confronto always-local-960 resta un controllo importante se si rivendica la convenienza dell'offload sul Motorola. Non è corretto trasferire automaticamente questi risultati a un microcontrollore, che potrebbe non avere memoria o runtime compatibili.

## 2. Osservazione non significa ground truth dello stato

L'agente riceve un'osservazione parziale, non lo stato fisico completo: non sa se un guanto non rilevato sia assente, nascosto o troppo piccolo. La memoria ricorrente può sfruttare la storia, ma non elimina questa ambiguità.

Per decidere sul frame f, usare `decisionContext.sourcePersons` e gli altri campi causali di `decisionContext`. NON usare `detectionResult.personQuality`, `postNmsDetections`, `inferenceDiagnostics` o il risultato del frame f: diventano disponibili solo dopo l'azione. Si possono ricavare feature aggiuntive dal risultato di un frame precedente, purché pubblicato prima della decisione e conservato in una cache causale.

### Esempio allegato dall'utente

- Frame da instradare: frame_000031; osservazione: frame_000030.
- `sourceAgeMs = 6,003692`: tempo dalla pubblicazione dell'osservazione.
- `sourceAdmissionAgeMs = 43,326462`: tempo dall'ammissione del frame sorgente, cioè una proxy inferiore all'età dall'esposizione del sensore.
- Le confidenze causali sono 0,80371094 helmet, 0,84375 vest, 0,7128906 gloves; non le confidenze del risultato di frame_000031.
- La telemetria riporta `sampleElapsedRealtimeMs = 26269737`, precedente alla decisione a circa 26269970,6 ms: in questo esempio è causalmente utilizzabile. Non assumere che valga per ogni riga senza verificarne il timestamp.
- L'esempio contiene safety_boots nel risultato completo e nelle feature storiche, ma non nella selezione UI: filtrare esplicitamente le classi per la policy. L'ordine e i nomi delle colonne non sono uno spazio delle osservazioni.

## 3. Osservazioni compatte approvate: nucleo iniziale

I percorsi relativi alla persona sottointendono `decisionContext.sourcePersons[i]`. Ogni valore mancante deve avere una maschera; uno zero di riempimento non deve significare automaticamente assenza o buona qualità.

### 3.1 Contesto e telemetria essenziale

| Feature | Origine | Perché mantenerla |
| --- | --- | --- |
| Disponibilità osservazione | `observationAvailable`, motivo di mancanza | Distingue avvio, risultato incompleto, fallimento e staleness. Codifica a categorie, non stringhe nella rete. |
| Età della scena sorgente | `sourceAdmissionAgeMs` | Una detection buona ma vecchia è meno informativa sulla scena attuale. Non è una penalità RTT. |
| Età dalla pubblicazione | `sourceAgeMs` | Distingue un risultato vecchio ricevuto ora da un risultato che non si aggiorna da tempo. |
| Sorgente della detection | `sourceProcessingSegment` | Confidenze, geometrie e distribuzioni dipendono dal modello; non trattarle come perfettamente intercambiabili. |
| Numero di persone rilevate | `sourcePersonCount` | Distingue scena senza persone rilevate e dati mancanti; non è il numero reale di persone. |
| Tempo dall'ultima decisione | differenza tra clock monotoni | Aiuta la memoria ricorrente quando i passi hanno durata diversa. Campo da derivare nel wrapper. |
| Ultima azione effettivamente eseguita | stato del controller | Non sempre coincide con la sorgente del risultato più recente, soprattutto con concorrenza. Da aggiungere al wrapper. |
| Ultimo esito operativo | `lastTerminalOutcome` | Successo, timeout, errore: non confondere errore di trasporto con PPE non rilevato. |
| Disponibilità remota nota | stato di connessione/esiti precedenti, con timestamp | Serve a escludere un'azione non eseguibile; WiFi o VPN attiva non garantiscono da soli server raggiungibile. Da definire senza ping futuri. |

Nel controller concorrente approvato includere `remoteInFlight`, età della richiesta e modalità operativa corrente, distinta dall'ultima azione e dalla sorgente dell'ultima detection. Con un solo slot remoto il numero di slot occupati è ridondante con `remoteInFlight`. I nomi e la codifica di questi nuovi campi saranno definiti nel wrapper, senza considerarli già disponibili nello schema 10.

Escludiamo dalla rete CPU, RAM, corrente, tensione, carica, livello batteria, temperature e thermal headroom: non sono costi dell'obiettivo e rischiano di introdurre correlazioni spurie con durata e distanza. Continuano a essere registrati e analizzati. Anche banda stimata, RSSI e RTT restano fuori dal nucleo iniziale; rivalutarli solo se dimostrano utilità per prevedere freschezza o disponibilità. Il prezzo remoto è una preferenza progettuale, non una stima energetica o di latenza. La telemetria essenziale è dunque soprattutto temporale e operativa.

### 3.2 Feature per persona

| Feature | Campo esistente | Uso e limite |
| --- | --- | --- |
| Area relativa della persona | `personAreaFraction` | Scala apparente; non distanza in metri. |
| Rapporto d'aspetto in pixel | `personAspectRatioPixels` | Posa, inquadratura, possibile troncamento; non prova di occlusione. |
| Contatto con i quattro bordi | `personTouchesFrameEdge.*` | Distingue soggetto che esce dall'immagine da perdita di detection a distanza. |
| Continuità del track | `trackStatus`, `trackGapMs` | Permette di invalidare statistiche attribuite a una persona nuova o dopo un gap. |

`trackId` serve ad associare la storia, non entra come numero nella rete. `personId` è locale al frame. Track age e match IoU restano diagnostici inizialmente, salvo necessità dimostrata. La confidenza della persona è una possibile estensione, ma NON è in `sourcePersons`: richiederebbe una derivazione causale dal precedente risultato, non un accesso al risultato corrente.

### 3.3 Feature per classe PPE, ripetute per helmet, safety_vest, gloves

| Feature | Campo esistente | Uso e limite |
| --- | --- | --- |
| Conteggio | `ppeByClass[c].detectedCount` | Conserva la differenza fra zero, uno e due guanti. Non imporre in presenza di occlusione un conteggio “corretto” di due. |
| Confidenza massima | `ppeByClass[c].maxConfidence` | Indizio di certezza del modello, NON accuratezza o probabilità calibrata. Per i guanti può nascondere la debolezza del secondo guanto: il conteggio limita ma non elimina questo problema. |
| Area minima del box PPE | `ppeByClass[c].minBoxAreaModelPx2` | Sensibile all'oggetto più piccolo; manca quando non c'è detection. Normalizzare la scala tra modello 640 e 960. |
| Frequenza recente di presenza | `temporalByClass[c].presenceRate` | Instabilità della presenza almeno una volta per classe; non distingue uno da due guanti. Accompagnare col numero di osservazioni e continuità del track. |
| Tempo dall'ultimo avvistamento | `temporalByClass[c].msSinceLastSeen` | Distingue assenza momentanea da prolungata; null se mai visto. Il valore memorizzato è relativo alla pubblicazione sorgente, non automaticamente al tempo attuale. |

Il nucleo include queste cinque grandezze per classe, con maschere e `eligibleObservations` come supporto alla validità temporale. Conteggi, tempi e dimensioni devono essere limitati e normalizzati con parametri determinati sul solo train e poi congelati. Nessun fitting dello scaler sul test.

Per confrontare l'area fra modelli usare, per esempio, `area640eq = areaModel * 640² / (inputWidth * inputHeight)` con le dimensioni del modello SORGENTE; eventualmente applicare log1p. Conservare il segmento sorgente. Questa normalizzazione rimuove il fattore di scala nominale ma non le differenze di detection né la perdita di dettaglio del JPEG. Le dimensioni non sono nel decisionContext attuale: devono essere recuperate dalla configurazione nota del modello precedente/cache causale. Il rapporto PPE/persona può restare quasi costante durante l'allontanamento: non è un misuratore di distanza.

### 3.4 Candidate da valutare, non tutte nel primo vettore

- `confidenceVariance` con `validConfidenceSamples`: varianza campionaria delle sole detection presenti, non degli zeri inventati. Utile per un'ablation, non indispensabile insieme a presenza e storia LSTM; pochi campioni remoti la rendono instabile/null.
- `disappearanceEvents`: ridondante in parte con presenceRate; sensibile alla frequenza delle osservazioni. Non confrontare conteggi con copertura temporale diversa come se fossero equivalenti.
- Area mediana PPE e `minAreaRatioToPerson`: informazioni di contesto aggiuntive, ma ridondanti in un primo modello.
- Confidenza minima fra i due guanti, quota di PPE non associati, confidenza della persona: derivabili dal precedente post-NMS completo, NON già presenti nel decisionContext proposto. Non richiedono nuove annotazioni, ma richiedono una nuova estrazione causale.
- `postNmsComplete`/output capped: soprattutto gate di validità. `candidatesAboveThreshold` e punteggi raw non sono simmetrici locale/remoto e non sono nel nucleo.

Non inserire: nomi file, frame ID, track ID numerici, timestamp assoluti, data/ora/scenario, hash, nomi modelli in stringa, GT, TP/FP/FN, futura qualità del remoto, latenza dell'azione ancora da eseguire. Questi restano metadati o informazioni dell'ambiente.

## 4. Multipersona e dimensione fissa

Non usare il massimo della confidenza sull'intero frame per sostituire la struttura per persona: nasconderebbe un lavoratore lontano dietro uno vicino.

Proposta da confermare: massimo K=3 slot di persona, assegnati stabilmente tramite trackId, con maschera di slot valido e conteggio overflow. Conservare gli slot dei track ancora validi; assegnare ai nuovi track gli slot liberi con ordinamento deterministico. Non azzerare la memoria globale LSTM a ogni cambio di persona: azzerare le statistiche dello slot e segnalarne la sostituzione. Se ci sono più di K persone, dichiarare il limite e definire una selezione prima del training, senza scegliere a posteriori la persona più conveniente.

K=3 non è un requisito già accettato: verificare la frequenza di multipersona nel train prima di fissarlo. La lista semantica sopra è la proposta revisionabile; dimensione esatta, ordine, clipping e maschere saranno congelati in un feature manifest versionato prima del primo training.

## 5. Ricompensa: qualità vera, non autoconfidenza

Decisione consolidata: `r = Q - lambda * I(REMOTE)`, con lambda > 0 da calibrare. Il termine remoto rappresenta la priorità edge/local-first, non RTT o consumo misurato. Non usare come reward una somma di confidenza, area e stabilità: un modello può essere stabilmente sicuro di un falso positivo, e un guanto realmente assente deve restare assente. Queste sono osservazioni; Q usa il confronto con annotazioni del frame scelto.

Proposta iniziale per la componente Q, da congelare nello step 4:

1. Matching uno-a-uno, stessa classe, IoU >= 0,5 sulle coordinate canoniche; stessa convenzione del pilot.
2. Per ciascuna delle quattro classi: `F1_c = 2 TP / (2 TP + FP + FN)`.
3. Se GT e predizioni sono entrambe vuote, F1_c=1: corretta assenza. Se solo una è vuota, F1_c=0. Questo va documentato perché i video senza PPE hanno un contributo di corretta assenza.
4. Prima versione: `Q = media delle quattro F1_c`, in [0,1]. Eventuale termine di localizzazione (media IoU dei TP, con convenzione esplicita nei casi vuoti) solo dopo ablation; evitare pesi arbitrari subito.
5. Applicare il prezzo remoto alla qualità del risultato dell'azione scelta. Nessun bonus alla confidenza e nessuna penalità diretta RTT o switch. Un tentativo senza risultato non è una predizione vuota riuscita: Q=0 ed esito di failure separato; definire nello step 4 quando una richiesta fallita ha consumato il prezzo remoto e come chiude la transizione.

Le due qualità controfattuali sono disponibili offline per costruire il simulatore e l'oracolo, ma alla policy arriva soltanto l'osservazione causalmente visibile. Le annotazioni non entrano né nell'actor né come input privilegiato del critic iniziale. In deployment non calcoliamo Q senza annotazioni: il modello usa la policy già appresa.

### Motivazione e calibrazione del prezzo remoto

La precedente proposta quality-only è superata: se il remoto è quasi sempre migliore e non costa nulla, always-remote può essere ottimale. Imporre soltanto la prima inferenza locale non risolve questo problema dalla seconda decisione in poi. Il prezzo approvato introduce invece una preferenza permanente per il locale, compatibile con entrambe le direzioni di movimento.

A titolo interpretativo, nel confronto immediato fra due risultati sullo stesso frame il remoto è conveniente quando `Q_remote - Q_local > lambda`. Questa differenza è disponibile all'oracolo offline, NON alla policy online prima della scelta. La policy ricorrente può inoltre tenere conto delle conseguenze future e non implementa necessariamente questa semplice soglia.

Studiare una griglia di lambda sul train, verificarla sul validation e fissare il valore prima del test. Includere lambda=0 come controllo quality-only. Documentare qualità, quota di offload, numero di passaggi e ritorni, comportamento in andata/ritorno e sensibilità fra run. Non scegliere lambda solo per ottenere un video suggestivo o una soglia attorno a 5–6 m. Valori troppo piccoli possono ancora produrre quasi sempre remoto, valori troppo grandi quasi sempre locale: il prezzo favorisce il compromesso, non garantisce da solo il comportamento desiderato.

Misurare always-local, always-remote, una regola semplice basata su feature e un oracolo per frame. Non basta superare always-local; se PPO replica always-remote, va riportato onestamente. Per il solo confronto immediato delle due qualità può bastare un router supervisionato: la motivazione per RL ricorrente è la storia parziale e dipendente dalle azioni, non il nome dell'algoritmo.

## 6. Clock, scheduler e out-of-order

### 6.1 Architettura approvata: modalità e passaggio controllato

Le azioni della policy restano due, LOCAL e REMOTE; gli stati di transizione sono responsabilità del controller, non nuove azioni della policy.

| Modalità/fase | Responsabilità |
| --- | --- |
| Avvio / LOCAL | Prima inferenza obbligatoriamente locale; poi elaborazione locale continua e decisioni causali. La scelta iniziale forzata va registrata, non attribuita all'agente. |
| Passaggio LOCAL → REMOTE | Avviare la richiesta remota; il locale può supportare la visualizzazione durante l'avvio. Segnalare modalità, richiesta pendente e azioni effettivamente eseguite. |
| REMOTE | Il remoto diventa produttore principale. Una sola richiesta in volo; per la successiva usare il frame più recente, non una coda arretrata. Non continuare ad avanzare indefinitamente l'overlay locale. |
| Passaggio REMOTE → LOCAL | Riprendere l'elaborazione locale; una risposta remota tardiva non deve far retrocedere l'overlay. Il costo e l'esito dell'eventuale richiesta già inviata restano nei log. |

Il punto esatto di handover va implementato e testato nello step 4. Non attendere indefinitamente una risposta remota “più fresca” mantenendo nel frattempo pubblicazioni locali continue: potrebbe non arrivarne mai una ammissibile. Serve un confine esplicito oltre il quale smettere di ammettere/pubblicare nuovo lavoro locale durante il passaggio confermato al remoto. La scelta di quel confine, la gestione di un lavoro locale già in corso e l'eventuale annullamento del passaggio non sono ancora fissati.

Non adottiamo lo scheduler completamente seriale fra i due backend. La concorrenza è però limitata e governata, non due flussi indipendenti senza arbitraggio. Nessuna promessa di assenza totale di attese: tenere l'ultimo overlay visibile evita uno schermo vuoto ma non produce box freschi. In modalità remota la frequenza di aggiornamento resta limitata dalle risposte disponibili, anche se la policy è stabile.

### 6.2 Invarianti di concorrenza e pubblicazione

Una scelta REMOTE mentre lo slot è occupato non deve lanciare una seconda richiesta: nello step 4 definire se rappresenti mantenimento della modalità o se quel punto non ammetta una nuova decisione di invio. Non trasformarla silenziosamente in LOCAL. Distinguere azione richiesta, azione eseguita, modalità e lavoro locale ausiliario; non contare ogni risultato ausiliario come una nuova decisione remunerata. Non si può assumere che, dopo la transizione, smetta il disordine: jitter, errori e richieste avviate prima di un cambio modalità richiedono comunque controlli.

Regola per pubblicazione: confrontare sessione e timestamp/sequence di acquisizione (o ammissione sul clock del telefono), non l'ordine delle risposte né la stringa frameId. Pubblicare solo se il frame è più recente di quello già mostrato; risultato vecchio conservato nei log con motivo, non visualizzato e non inserito retroattivamente nel tracker/stato corrente. Mai confrontare clock del server e del telefono senza sincronizzazione verificata.

Con locale continuamente più fresco, tutte le risposte remote possono risultare obsolete: la sola regola di scarto rischia di rendere il ramo remoto invisibile. Il passaggio controllato approvato serve proprio a interrompere questa competizione a regime remoto. Non introduciamo ora tracking predittivo o riallineamento spaziale dei box remoti.

Il ritorno al locale non deve essere innescato automaticamente dalla sola confidenza remota alta: non dimostra che il modello locale sia tornato sufficiente. La policy deve poter usare scala, storia, modello sorgente e sequenze di avvicinamento. Eventuali inferenze locali di sondaggio durante la modalità remota sarebbero una scelta ulteriore, non approvata implicitamente né simulabile come osservazione gratuita del controfattuale locale.

### 6.3 Freschezza: dettagli realmente presenti nel codice

`QualityStateTracker.snapshot()` applica oggi il limite di 1 s a `sourceAgeMs`, cioè all'età dalla PUBBLICAZIONE. Non applica un limite all'età dall'ammissione. Una risposta su un frame di 5 s fa appena pubblicata può quindi avere `observationAvailable=true`. Inoltre `sourcePersons` viene rimosso quando il gate di pubblicazione scade.

Il tracker calcola finestra di 1 s, gap di track 1,5 s, varianza e lastSeen usando tempi di pubblicazione. Non sono statistiche temporali del sensore; il trasporto modifica la storia. A ritmi remoti lenti, varianza può essere nulla/non definita e i track possono ripartire. Non copiare queste impostazioni nel replay a circa 1 frame/s assumendo equivalenza con il flusso mobile veloce.

Prima del training va definito se mantenere la semantica di pubblicazione con maschere e gap, oppure ricostruire la storia sui tempi di ammissione dei frame con una nuova versione delle feature. In ogni caso usare `sourceAdmissionAgeMs` nel vettore e non chiamarlo AoI esatta dal sensore. Non inventare un limite di 200 ms che escluda sistematicamente il remoto: non è stato approvato un vincolo rigido di latenza.

Un risultato tardivo può descrivere correttamente il proprio frame senza essere utile all'overlay corrente. Scegliere una reward di qualità per immagine come sopra significa NON ottimizzare direttamente la qualità della scena mostrata ora. Valutare quest'ultima separatamente richiede GT temporale e una definizione di utilità del risultato consegnato.

## 7. Simulazione e dati: non ignorare il tempo perché manca il costo RTT

Assenza di penalità RTT non significa pubblicazione istantanea nel simulatore. Un risultato deve entrare nelle osservazioni solo dopo il suo completamento simulato. I log baseline servono a modellare i ritardi operativi; i replay annotati servono a modellare qualità e osservazioni dei due percorsi.

Gli attuali frame annotati sono campionati circa ogni secondo, non a 30 fps. Non replicare un frame decine di volte per fingere campioni indipendenti, né interpolare automaticamente box GT. Per un primo prototipo si può dichiarare una cadenza discreta grossolana compatibile con i dati; per osservazioni più dense bisogna estrarre ulteriori frame e inferire su di essi, mantenendo reward/valutazione solo dove esiste GT verificata.

Sono da congelare unità dello step, durata degli episodi e sconto. Se si somma Q per un tempo fisico fisso, il locale più veloce ottiene più occasioni di ricompensa: si introduce implicitamente una preferenza di throughput. Se si usano episodi di N decisioni, non rappresentano necessariamente la stessa durata o gli stessi frame. Documentare il compromesso e confrontare sempre la qualità sui frame comuni, oltre ai risultati temporali del controller. Un replay a pubblicazione immediata può essere un baseline offline, non una simulazione fedele della VPN.

RecurrentPPO supporta LSTM; occorre mantenere correttamente lo stato ricorrente e resettarlo all'inizio degli episodi. Gymnasium separa osservazione, reward e informazioni diagnostiche: mettere GT/metriche privilegiate nelle informazioni dell'ambiente, non nel vettore della policy.

Fonti primarie di riferimento: [RecurrentPPO](https://sb3-contrib.readthedocs.io/en/master/modules/ppo_recurrent.html), [Gymnasium Env](https://gymnasium.farama.org/api/env/).

## 8. Step 4: parametri e gate prima del notebook di training

1. Tradurre l'architettura approvata in una macchina a stati e fissare punti decisionali, confine di handover, gestione dello slot remoto occupato e log delle azioni forzate/ausiliarie. Valutare esplicitamente entrambe le direzioni e un episodio che inizi con soggetto lontano.
2. Congelare formula Q, classe negativa/assenza, unità del passo, applicazione del prezzo alle richieste effettive e regole dei timeout. Preparare la calibrazione di lambda senza usare il test.
3. Definire vettore, maschere, numero di slot, gestione del modello sorgente e parametri temporali. Congelare una versione distinta dall'export schema 10.
4. Estendere i replay agli altri video train; verificare associazione persona/PPE e causalità. Il val già esaminato può guidare il progetto, il test non deve farlo.
5. Verificare con casi sintetici avvio, nessuna persona, PPE davvero assente, risultato vecchio, timeout, cambio modello, track reset e out-of-order. Verificare che il handover non attenda per sempre una risposta remota continuamente superata dal locale.
6. Solo allora implementare ambiente e baseline, poi addestrare PPO-LSTM. Nessuna modifica ad app, reward o scheduler è stata eseguita con questo documento.

## 9. Criterio di successo sperimentale

Dimostrare su sequenze indipendenti e ripetute che l'agente preferisce il locale quando sufficiente, ricorre al remoto quando il vantaggio qualitativo giustifica lambda e sa tornare al locale durante l'avvicinamento. Un video dimostrativo è utile, ma va accompagnato da qualità, quota di offload, timeline delle azioni, età dei risultati e variabilità fra episodi. Un limite in metri, una transizione monotona o una probabilità di offload prossima a 1 non vengono imposti né garantiti in anticipo. Confrontare sempre con le baseline semplici e riportare anche i casi di fallimento.
