# Sleep Mode: specifiche funzionali

Sveglia l'utente, con la sola vibrazione, quando entra nel raggio di una stazione del suo viaggio.
Funziona con il solo telefono (Android 8 o successivo), con lo smartwatch o con entrambi. Telefono e
watch si dividono i compiti solo se ci sono tutti e due.

## 1. Il viaggio

- L'elenco dei treni seguiti (Impostazioni → Smartwatch) è l'**itinerario**, nell'ordine degli orari.
- **La prima stazione è la partenza**: lì la sveglia non suona. Suona sulle successive e sulla
  stazione finale. Con almeno 2 stazioni in elenco una card gialla lo ricorda.
- **La stazione finale è obbligatoria** per attivare Sleep Mode: ha stazione e raggio, ma nessun
  treno. Senza, la funzione resta spenta.

| Viaggio           | Elenco dei treni        | Stazione finale | Dove suona                |
|-------------------|-------------------------|-----------------|---------------------------|
| Diretto           | Bologna                 | Milano          | Milano                    |
| Con cambio        | Bologna, Modena         | Milano          | Modena, poi Milano        |
| Andata e ritorno  | Bologna 08:00, Milano 18:00 | Bologna     | Milano, poi Bologna       |

- Due voci di fila sulla stessa stazione non formano un tratto: quello si salta.
- Un treno scelto solo per numero non ha un orario: finché non compare in tabellone il suo tratto
  non parte. Il telefono lo cerca sul monitor ogni 30 minuti, anche senza watch.
- Le stazioni su cui svegliarsi devono avere le coordinate, altrimenti Sleep Mode non si attiva.

## 2. Il raggio

- Da 5 a 50 km, predefinito 15, modificabile. Ogni stazione può avere il suo, tranne la partenza.
- Si scrive in un campo che accetta solo numeri e si salva appena è tra 5 e 50; la mappa, ferma e con
  la stazione al centro, mostra il cerchio. Fuori da lì il campo segnala l'errore e resta l'ultimo
  raggio valido.
- **Raggio effettivo**: mai oltre metà della distanza dalla stazione di partenza del tratto. Tra Bologna
  e Modena (circa 40 km) con un raggio di 50 si partirebbe già dentro l'area; la pagina lo segnala.
- Sui treni veloci i raggi piccoli lasciano poco margine: a 300 km/h 5 km sono circa un minuto.

## 3. Una sessione

Una sessione segue un tratto. Ce n'è una alla volta: la successiva si apre quando finisce quella in
corso, se la sua fascia è già iniziata.

| Momento                     | Cosa succede                                                         |
|-----------------------------|----------------------------------------------------------------------|
| 90 min prima della partenza | Compare la notifica pinnata, senza leggere la posizione              |
| 10 min prima della partenza | Si comincia a leggere la posizione                                   |
| Entrata nell'area           | Scatta la sveglia                                                    |
| Sveglia spenta              | Fine del tratto: si passa al successivo                              |

La sveglia scatta solo **passando da fuori a dentro** l'area, con una posizione precisa almeno quanto
metà raggio o con due posizioni di fila dentro l'area. Se si parte già dentro, serve prima uscire.

**Una sessione finisce da sola** se:

- 60 minuti dopo la partenza (più il ritardo letto una volta dal monitor) l'utente si è spostato meno
  di 3 km: non è salito. Se il monitor non si legge si concedono altri 30 minuti;
- passano 8 ore dalla partenza senza che la sveglia scatti;
- la sveglia suona per 30 minuti senza che nessuno la spenga.

L'azione **Interrompi per oggi** nella notifica chiude tutti i tratti della giornata. I treni valgono
ogni giorno: non c'è una scelta dei giorni della settimana.

### Lettura della posizione

- Ogni quanto: il tempo minimo per arrivare all'area a 300 km/h, tra 30 secondi (60 sul watch) e 5
  minuti.
- Precisione bilanciata; alta entro 10 km dall'area.
- Con il Fused Location Provider; senza Google Play Services, sul telefono, con il LocationManager.
- La distanza è **in linea d'aria**: su percorsi tortuosi la barra è un'approssimazione e non torna
  mai indietro.

## 4. Telefono e smartwatch

L'utente sceglie chi legge la posizione: **Telefono** (predefinito) o **Smartwatch**.

- **Telefono**, o nessun watch: il telefono fa tutto e il watch riceve solo la sveglia.
- **Smartwatch**: durante la sessione sono attivi entrambi. Il watch legge la posizione e manda i dati
  al telefono, a ogni posizione e almeno ogni 2 minuti. Il telefono resta in attesa e ne mostra la
  notifica.

**Il telefono subentra** se la batteria del watch è al 10% o meno, se non ne ha notizie da 5 minuti o
se il watch non riceve posizioni da 5 minuti. Se all'apertura il watch non è raggiungibile, subentra
subito. Non si distingue un watch spento da uno scollegato: in entrambi i casi il telefono resta fino
a fine sessione, senza rimbalzi. Il passaggio inverso, dal telefono al watch, non c'è.

La sveglia suona su tutti i dispositivi raggiungibili e si spegne da uno qualsiasi.

| Percorso (Data Layer) | Tipo     | Direzione | Contenuto                              |
|-----------------------|----------|-----------|----------------------------------------|
| `/sleep/config`       | DataItem | T → W     | Impostazioni e treni                   |
| `/sleep/state`        | Messaggio | W → T    | Distanze, batteria, posizione assente  |
| `/sleep/alarm`        | Messaggio | T ↔ W    | La sveglia è scattata                  |
| `/sleep/stop`         | Messaggio | T ↔ W    | Sessione finita, o giornata interrotta |
| `/sleep/takeover`     | Messaggio | T → W    | Da ora legge il telefono               |

## 5. Notifica e sveglia

**Notifica pinnata**

- Android 16 e successivi: `ProgressStyle` con il progress point dove scatta la sveglia, due segmenti
  (viaggio e area) e Live Update con la distanza nella tacca di stato.
- Versioni precedenti: barra normale e testo "Mancano 34 km alla sveglia", senza il punto.
- Watch: attività in corso sul quadrante.
- Un tocco apre l'app sul tabellone, senza l'intro; se l'intro è in corso sfuma come con SKIP.

**Sveglia**: schermata intera anche sopra il blocco schermo, con il pulsante **Spegni**, e vibrazione
ripetuta senza alcun suono.

## 6. Permessi

| Permesso                        | Senza                                                      |
|---------------------------------|------------------------------------------------------------|
| Posizione                       | Sleep Mode non può funzionare                              |
| Notifiche                       | Sleep Mode non può funzionare                              |
| Posizione sempre attiva         | Per partire serve toccare una notifica                     |
| Sveglie e promemoria            | La sessione può partire con qualche minuto di ritardo      |
| Schermo intero                  | La sveglia è una notifica in evidenza con l'azione Spegni  |

Con la preferenza Smartwatch servono i permessi anche sul telefono, per poter subentrare.

## 7. Limiti noti

- **Senza posizione la sveglia non scatta**: nelle gallerie, o a GPS spento, la notifica dice
  "Posizione non disponibile" e si aspetta la prossima posizione.
- **"Pinnata" non è garantito**: da Android 14 l'utente può togliere la notifica di un servizio in
  foreground. Il servizio continua e la sveglia suona lo stesso.
- Alcuni produttori chiudono i servizi in background in modo aggressivo: il servizio riparte dallo
  stato salvato, ma non è garantito che il sistema lo lasci fare.
- **Play Store**: la posizione in background richiede una dichiarazione specifica in fase di
  pubblicazione.
