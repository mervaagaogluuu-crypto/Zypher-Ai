import { useState } from 'react'
import {
  Aperture, ArrowUpRight, Clock3, Film, FolderOpen,
  HelpCircle, Layers3, Menu, Plus, Settings2, Sparkles, WandSparkles,
  ChevronDown, Image as ImageIcon, Play, X, UserRound, Globe2, ShieldCheck, Upload, LockKeyhole
} from 'lucide-react'

const examples = [
  { title: 'Neon city at midnight', type: 'Cinematic · 8 Sek.', tone: 'violet', art: 'city' },
  { title: 'Into the wild', type: 'Nature · 5 Sek.', tone: 'green', art: 'forest' },
  { title: 'Future in motion', type: 'Sci-Fi · 10 Sek.', tone: 'blue', art: 'future' },
]

export default function App() {
  const [prompt, setPrompt] = useState('')
  const [ratio, setRatio] = useState('16:9')
  const [duration, setDuration] = useState('10 Sek.')
  const [model, setModel] = useState('Zypher Motion')
  const [notice, setNotice] = useState(false)
  const [menuOpen, setMenuOpen] = useState(false)
  const [authOpen, setAuthOpen] = useState(false)
  const [publishOpen, setPublishOpen] = useState(false)
  const [authNotice, setAuthNotice] = useState('')
  const [publishNotice, setPublishNotice] = useState('')
  const [publicTitle, setPublicTitle] = useState('')
  const [publicDescription, setPublicDescription] = useState('')
  const [policyAccepted, setPolicyAccepted] = useState(false)

  return (
    <div className="app-shell">
      <aside className={`sidebar ${menuOpen ? 'sidebar-open' : ''}`}>
        <div className="brand"><div className="brand-mark"><Aperture size={21}/></div><span>zypher<span className="brand-ai">.ai</span></span></div>
        <div className="workspace-label">WORKSPACE <ChevronDown size={13}/></div>
        <button className="workspace-switch"><div className="workspace-avatar">Z</div><span>Mein Workspace</span><ChevronDown size={15}/></button>
        <div className="nav-label">MENÜ</div>
        <nav className="nav-list">
          <a className="nav-item active" href="#studio"><WandSparkles size={18}/> Video Studio <span className="nav-dot"/></a>
          <a className="nav-item" href="#library"><Layers3 size={18}/> Meine Projekte</a>
          <a className="nav-item" href="#assets"><FolderOpen size={18}/> Medienbibliothek</a>
          <a className="nav-item" href="#community"><Globe2 size={18}/> Community</a>
        </nav>
        <div className="sidebar-bottom">
          <div className="free-card"><div className="free-card-icon"><Sparkles size={16}/></div><div><strong>100 % kostenlos</strong><p>Zypher AI soll für alle frei zugänglich sein. Ohne Abo und ohne Paywall.</p></div><span className="free-pill">FREE</span></div>
          <a className="nav-item" href="#settings"><Settings2 size={18}/> Einstellungen</a>
          <a className="nav-item" href="#help"><HelpCircle size={18}/> Hilfe & Support</a>
          <div className="profile"><div className="profile-avatar">Z</div><div><strong>Zypher</strong><small>Free Workspace</small></div><button aria-label="Profiloptionen"><ChevronDown size={16}/></button></div>
        </div>
      </aside>

      <main className="main-area" id="studio">
        <header className="topbar"><button className="mobile-menu" onClick={() => setMenuOpen(!menuOpen)} aria-label="Menü öffnen"><Menu/></button><div className="breadcrumb">Workspace <span>/</span> <strong>Video Studio</strong></div><div className="top-actions"><span className="status-pill"><i/> Studio Preview</span><button className="login-button" onClick={()=>{setAuthNotice('');setAuthOpen(true)}}><UserRound size={15}/> Anmelden</button></div></header>
        <div className="content">
          <section className="welcome"><div><div className="eyebrow"><Sparkles size={14}/> DEIN KREATIVER KI-SPACE</div><h1>Deine Ideen. <span>In Bewegung.</span></h1><p>Verwandle deine Vorstellungskraft in beeindruckende Videos.</p><div className="free-promise"><Sparkles size={13}/> Für alle kostenlos. Keine Abos. Keine Paywall.</div></div><div className="welcome-orb"><div className="orb-ring ring-one"/><div className="orb-ring ring-two"/><Sparkles size={28}/></div></section>

          <section className="studio-grid">
            <div className="create-panel panel">
              <div className="panel-heading"><div className="heading-icon"><WandSparkles size={18}/></div><div><h2>Video erstellen</h2><p>Beschreibe, was du sehen möchtest.</p></div><span className="step-label">01 / CREATE</span></div>
              <label className="field-label" htmlFor="prompt">DEIN PROMPT</label>
              <div className="prompt-wrap"><textarea id="prompt" value={prompt} onChange={e => {setPrompt(e.target.value); setNotice(false)}} placeholder="Eine filmreife Kamerafahrt durch eine futuristische Stadt bei Nacht. Neonlichter spiegeln sich auf dem regennassen Asphalt..." maxLength={1200}/><div className="prompt-footer"><span><Sparkles size={14}/> Tipp: Beschreibe Motiv, Bewegung, Licht und Stimmung.</span><small>{prompt.length}/1200</small></div></div>
              <div className="settings-row">
                <div className="setting-group"><label className="field-label">FORMAT</label><div className="choice-row">{['16:9','9:16','1:1'].map(v=><button key={v} onClick={()=>setRatio(v)} className={`choice ${ratio===v?'selected':''}`}><span className={`ratio-icon ratio-${v.replace(':','')}`}/>{v}</button>)}</div></div>
                <div className="setting-group duration-group"><label className="field-label">VIDEO-LÄNGE <span className="duration-cap">BIS ZU 60 SEK.</span></label><div className="choice-row duration-choices">{['5 Sek.','10 Sek.','15 Sek.','20 Sek.','30 Sek.','45 Sek.','60 Sek.'].map(v=><button key={v} onClick={()=>setDuration(v)} className={`choice ${duration===v?'selected':''}`}><Clock3 size={13}/>{v}</button>)}</div><p className="duration-help">Für längere Videos planen wir später mehrere Szenen und setzen sie zu einem Clip zusammen.</p></div>
              </div>
              <div className="model-select"><div><span className="field-label">KI-MODELL</span><div className="model-name"><div className="model-symbol"><Aperture size={16}/></div><strong>{model}</strong><span className="model-tag">BETA</span></div></div><select value={model} onChange={e=>setModel(e.target.value)} aria-label="KI-Modell"><option>Zypher Motion</option><option>Zypher Cinema</option><option>Zypher Fast</option></select></div>
              <button className="generate-button" onClick={()=>setNotice(true)}><Sparkles size={18}/> Video generieren <span>→</span></button>
              {notice && <div className="notice"><div className="notice-icon"><InfoIcon/></div><div><strong>Studio-Grundgerüst steht!</strong><p>Die Oberfläche unterstützt jetzt eine Ziellänge bis 60 Sekunden. Für echte Generierung verbinden wir später einen Videoanbieter; längere Clips können je nach Modell aus mehreren Szenen zusammengesetzt werden.</p></div><button onClick={()=>setNotice(false)} aria-label="Hinweis schließen"><X size={15}/></button></div>}
              <p className="fine-print">Mit dem Generieren stimmst du unseren Nutzungsbedingungen zu.</p>
            </div>

            <div className="preview-panel panel"><div className="preview-heading"><div><h2>Vorschau</h2><p>Dein kreatives Ergebnis erscheint hier.</p></div><span className="preview-live"><i/> LIVE PREVIEW</span></div><div className="preview-screen"><div className="preview-grid"/><div className="preview-glow glow-a"/><div className="preview-glow glow-b"/><div className="preview-center"><div className="preview-play"><Play size={22} fill="currentColor"/></div><strong>Dein nächstes Meisterwerk</strong><span>Dein Video wird hier angezeigt</span></div><div className="preview-corner">ZY / 001</div></div><div className="preview-meta"><div><span>FORMAT</span><strong>{ratio}</strong></div><div><span>DAUER</span><strong>{duration}</strong></div><div><span>MAX. ZIELLÄNGE</span><strong>60 Sek.</strong></div></div></div>
          </section>

          <section className="examples-section" id="library"><div className="section-title"><div><div className="eyebrow">INSPIRATION</div><h2>Starte mit einer Idee</h2></div><button className="text-button" onClick={()=>setPrompt('Ein filmischer Clip mit dynamischer Kamerafahrt, atmosphärischem Licht und detailreicher Umgebung.')}>Beispiel-Prompt nutzen <ArrowUpRight size={15}/></button></div><div className="example-grid">{examples.map((item,i)=><button className="example-card" key={item.title} onClick={()=>setPrompt(['Eine futuristische Großstadt bei Nacht, Neonlichter spiegeln sich auf nassem Asphalt, langsame filmische Kamerafahrt.','Ein dichter, mystischer Wald im Morgennebel, Sonnenstrahlen brechen durch die Baumkronen, ruhige Kamerabewegung.','Eine futuristische Welt mit schwebender Architektur und leuchtenden Energielinien, dynamische Kamerafahrt.'][i])}><div className={`example-art art-${item.art}`}><div className="art-shape"/><div className="art-caption"><Film size={14}/> PROMPT IDEE 0{i+1}</div><div className="art-play"><Play size={15} fill="currentColor"/></div></div><div className="example-info"><div><strong>{item.title}</strong><span>{item.type}</span></div><Plus size={18}/></div></button>)}</div></section>
          <section className="community-section panel" id="community">
            <div className="section-title"><div><div className="eyebrow"><Globe2 size={13}/> ZYPHER COMMUNITY</div><h2>Deine Videos. Deine Bühne.</h2><p className="community-intro">Veröffentliche eigene Kreationen, entdecke Ideen anderer und entscheide selbst, was öffentlich sichtbar ist.</p></div><button className="publish-button" onClick={()=>{setPublishNotice('');setPublishOpen(true)}}><Upload size={15}/> Video veröffentlichen</button></div>
            <div className="community-empty"><div className="community-empty-icon"><Film size={23}/></div><strong>Die Community startet bald</strong><span>Hier erscheinen öffentliche Videos der Zypher-Community. Private Projekte bleiben privat.</span></div>
            <div className="safety-strip"><ShieldCheck size={17}/><div><strong>Eine kreative Community mit klaren Grenzen</strong><p>Keine explizite Gewalt oder Gore, keine Darstellung oder Verherrlichung von Tötungen und keine Verherrlichung, Bewerbung oder Anleitung zu Drogenhandel und Drogenkonsum. Neutrale, nicht-anleitende fiktionale Szenen können im Kontext erlaubt sein.</p></div></div>
          </section>
          <footer className="footer"><span>© 2026 Zypher AI</span><span>100 % kostenlos für alle <Sparkles size={12}/></span><span>Version 0.1.0 · Preview</span></footer>
        </div>
      </main>
      {authOpen && <div className="modal-backdrop" onClick={()=>setAuthOpen(false)}><section className="zypher-modal" role="dialog" aria-modal="true" aria-labelledby="auth-title" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setAuthOpen(false)} aria-label="Schließen"><X size={18}/></button><div className="modal-symbol"><UserRound size={22}/></div><h2 id="auth-title">Willkommen bei Zypher AI</h2><p className="modal-subtitle">Erstelle kostenlos dein Konto oder melde dich an.</p><div className="provider-list">{[['G','Google'],['●','Apple'],['▦','Microsoft'],['◉','Discord'],['@','E-Mail']].map(([icon,name])=><button key={name} onClick={()=>setAuthNotice(name+'-Anmeldung wird nach Einrichtung des Authentifizierungs-Backends aktiviert.')}><span className="provider-letter">{icon}</span> Weiter mit {name}</button>)}</div><p className="modal-note"><LockKeyhole size={13}/> Sicherer Login. Keine kostenpflichtigen Abos.</p><p className="modal-note">Eine direkte Anmeldung mit ChatGPT ist kein allgemein verfügbarer Login-Standard. Eine unterstützte OpenAI-Integration prüfen wir separat.</p>{authNotice && <div className="modal-notice">{authNotice}</div>}</section></div>}
      {publishOpen && <div className="modal-backdrop" onClick={()=>setPublishOpen(false)}><section className="zypher-modal publish-modal" role="dialog" aria-modal="true" aria-labelledby="publish-title" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setPublishOpen(false)} aria-label="Schließen"><X size={18}/></button><div className="modal-symbol"><Globe2 size={22}/></div><h2 id="publish-title">Video veröffentlichen</h2><p className="modal-subtitle">Teile deine Kreation mit der Zypher-Community. Du behältst die Kontrolle über deine Inhalte.</p><label className="field-label" htmlFor="public-title">VIDEOTITEL</label><input id="public-title" value={publicTitle} onChange={e=>setPublicTitle(e.target.value)} placeholder="Gib deinem Video einen Titel"/><label className="field-label" htmlFor="public-description">BESCHREIBUNG</label><textarea id="public-description" value={publicDescription} onChange={e=>setPublicDescription(e.target.value)} placeholder="Worum geht es in deinem Video?"/><label className="policy-check"><input type="checkbox" checked={policyAccepted} onChange={e=>setPolicyAccepted(e.target.checked)}/> Ich bestätige, dass ich die Community-Regeln einhalte und die nötigen Rechte an meinem Video besitze.</label><div className="publish-privacy"><LockKeyhole size={15}/> Vor Veröffentlichung gibt es eine Inhaltsprüfung. Private Projekte werden nicht automatisch geteilt.</div><button className="generate-button" disabled={!publicTitle.trim() || !policyAccepted} onClick={()=>setPublishNotice('Die Veröffentlichungsmaske ist vorbereitet. Konten, Upload, Moderation und öffentliche Galerie werden mit dem Backend aktiviert.')}>Weiter zur Prüfung <span>→</span></button>{publishNotice && <div className="modal-notice">{publishNotice}</div>}</section></div>}
      {menuOpen && <button className="mobile-scrim" onClick={()=>setMenuOpen(false)} aria-label="Menü schließen"/>}
    </div>
  )
}

function InfoIcon() {
  return <ImageIcon size={17}/>
}
