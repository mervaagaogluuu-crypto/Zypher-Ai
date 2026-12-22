import { useState } from 'react'
import {
  Aperture, ArrowUpRight, Clock3, Film, FolderOpen,
  HelpCircle, Layers3, Menu, Plus, Settings2, Sparkles, WandSparkles,
  ChevronDown, Image as ImageIcon, Play, X, UserRound, Globe2, ShieldCheck, Upload, LockKeyhole,
  Clapperboard, AudioLines, SlidersHorizontal, UserRoundPlus, Download, Search,
  FileVideo, FolderPlus, Mic, Music2, CircleHelp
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
          <a className="nav-item" href="#projects"><Layers3 size={18}/> Meine Projekte</a>
          <a className="nav-item" href="#assets"><FolderOpen size={18}/> Medienbibliothek</a>
          <a className="nav-item" href="#storyboard"><Clapperboard size={18}/> Storyboard</a>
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
              <CreativeControls />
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
          <ToolWorkspace />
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

function CreativeControls() {
  const [activeTab, setActiveTab] = useState('motion')
  const [toolNotice, setToolNotice] = useState('')
  const [negativePrompt, setNegativePrompt] = useState('')
  const [cameraMove, setCameraMove] = useState('Cinematic Dolly')
  const [motion, setMotion] = useState('Natürlich')
  const [quality, setQuality] = useState('Hoch')
  const [fps, setFps] = useState('24 FPS')
  const preview = (name: string) => setToolNotice(name + ' ist als Oberfläche vorbereitet. Die technische Anbindung folgt in einem späteren Entwicklungsschritt.')
  return <>
    <section className="tool-suite" id="tools">
      <div className="section-title"><div><div className="eyebrow"><SlidersHorizontal size={13}/> DEINE WERKZEUGE</div><h2>Kreativ-Tools</h2><p className="tool-intro">Passe Bewegung, Kamera, Stil, Audio und technische Details direkt für dein Video an.</p></div><span className="preview-tag">UI-VORSCHAU</span></div>
      <div className="tool-tabs">
        {[['motion','Bewegung'],['camera','Kamera'],['look','Look & Stil'],['audio','Audio'],['advanced','Erweitert']].map(([id,label])=><button key={id} className={activeTab===id?'active':''} onClick={()=>setActiveTab(id)}>{label}</button>)}
      </div>
      <div className="tool-panel panel">
        {activeTab==='motion' && <div className="tool-grid"><div><label className="field-label">BEWEGUNGSSTIL</label><select value={motion} onChange={e=>setMotion(e.target.value)}><option>Natürlich</option><option>Sanft & ruhig</option><option>Dynamisch</option><option>Action / schnell</option><option>Zeitlupe</option></select></div><div><label className="field-label">KAMERABEWEGUNG</label><select value={cameraMove} onChange={e=>setCameraMove(e.target.value)}><option>Cinematic Dolly</option><option>Tracking Shot</option><option>Orbit / 360°</option><option>Crane / Schwenk</option><option>Handkamera</option><option>Statische Kamera</option></select></div><div><label className="field-label">BEWEGUNGSINTENSITÄT</label><input type="range" min="0" max="100" defaultValue="55"/></div><div><label className="field-label">KAMERA-GESCHWINDIGKEIT</label><input type="range" min="0" max="100" defaultValue="45"/></div></div>}
        {activeTab==='camera' && <div className="tool-grid"><div><label className="field-label">BLICKWINKEL</label><select><option>Augenhöhe</option><option>Low Angle</option><option>High Angle</option><option>Vogelperspektive</option><option>Froschperspektive</option></select></div><div><label className="field-label">OBJEKTIV / BRENNWEITE</label><select><option>35 mm · Cinematic</option><option>18 mm · Weitwinkel</option><option>50 mm · Natürlich</option><option>85 mm · Portrait</option><option>Teleobjektiv</option><option>Makro</option></select></div><div><label className="field-label">SCHÄRFENTIEFE</label><select><option>Filmisch / Bokeh</option><option>Durchgehend scharf</option><option>Sehr geringe Tiefe</option></select></div><div><label className="field-label">KAMERASTABILITÄT</label><select><option>Stabilisiert</option><option>Leichte Handkamera</option><option>Dokumentarisch</option></select></div></div>}
        {activeTab==='look' && <div className="tool-grid"><div><label className="field-label">VISUELLER STIL</label><select><option>Fotorealistisch</option><option>Film / Kino</option><option>Anime</option><option>3D-Animation</option><option>Illustration</option><option>Dokumentarisch</option></select></div><div><label className="field-label">LICHTSTIMMUNG</label><select><option>Natürlich</option><option>Golden Hour</option><option>Neon / Nacht</option><option>Dramatisch</option><option>Soft Studio</option></select></div><div><label className="field-label">FARBLOOK</label><select><option>Neutral</option><option>Teal & Orange</option><option>Kühl</option><option>Warm</option><option>Monochrom</option></select></div><div><label className="field-label">DETAILGRAD</label><select value={quality} onChange={e=>setQuality(e.target.value)}><option>Standard</option><option>Hoch</option><option>Ultra</option></select></div></div>}
        {activeTab==='audio' && <div className="tool-grid"><div className="tool-feature"><Music2/><strong>Musik & Soundtrack</strong><span>Musikstil, Stimmung und Tempo festlegen</span><button onClick={()=>preview('Musikbibliothek')}>Musik auswählen</button></div><div className="tool-feature"><Mic/><strong>Voice-over & Sprache</strong><span>Sprecher, Sprache und Text vorbereiten</span><button onClick={()=>preview('Voice-over')}>Stimme konfigurieren</button></div><div className="tool-feature"><AudioLines/><strong>Soundeffekte</strong><span>Umgebungsgeräusche und Effekte planen</span><button onClick={()=>preview('Soundeffekte')}>Effekte hinzufügen</button></div></div>}
        {activeTab==='advanced' && <div className="tool-grid"><div><label className="field-label">BILDRATE</label><select value={fps} onChange={e=>setFps(e.target.value)}><option>24 FPS</option><option>25 FPS</option><option>30 FPS</option><option>50 FPS</option><option>60 FPS</option></select></div><div><label className="field-label">GENERIERUNGSQUALITÄT</label><select><option>Ausgewogen</option><option>Qualität priorisieren</option><option>Geschwindigkeit priorisieren</option></select></div><div><label className="field-label">NEGATIVE PROMPT</label><textarea className="tool-textarea" value={negativePrompt} onChange={e=>setNegativePrompt(e.target.value)} placeholder="Was soll im Video vermieden werden?"/></div><div><label className="field-label">SEED / REPRODUZIERBARKEIT</label><input placeholder="Automatisch oder feste Seed-ID"/></div></div>}
        <div className="tool-footer"><span>Aktuelle Auswahl: {motion} · {cameraMove} · {fps}</span><button onClick={()=>preview('Werkzeug-Einstellungen')}>Einstellungen übernehmen <ArrowUpRight size={14}/></button></div>
        {toolNotice && <div className="modal-notice">{toolNotice}</div>}
      </div>
    </section>
  </>
}

function ToolWorkspace() {
  const [toolNotice, setToolNotice] = useState('')
  const [projectSearch, setProjectSearch] = useState('')
  const [assetFilter, setAssetFilter] = useState('Alle')
  const [settingsTab, setSettingsTab] = useState('Profil')
  const preview = (name: string) => setToolNotice(name + ' ist als Oberfläche vorbereitet. Die technische Anbindung folgt in einem späteren Entwicklungsschritt.')
  return <>
    <section className="tool-suite" id="tools">
      <div className="section-title"><div><div className="eyebrow"><SlidersHorizontal size={13}/> DEINE WERKZEUGE</div><h2>Das komplette Kreativ-Studio</h2><p className="tool-intro">Alle wichtigen Regler und Werkzeuge an einem Ort. Noch Vorschau, später mit der Zypher-Engine verbunden.</p></div><span className="preview-tag">UI-VORSCHAU</span></div>
      <div className="tool-tabs">
        {[['motion','Bewegung'],['camera','Kamera'],['look','Look & Stil'],['audio','Audio'],['advanced','Erweitert']].map(([id,label])=><button key={id} className={activeTab===id?'active':''} onClick={()=>setActiveTab(id)}>{label}</button>)}
      </div>
      <div className="tool-panel panel">
        {activeTab==='motion' && <div className="tool-grid"><div><label className="field-label">BEWEGUNGSSTIL</label><select value={motion} onChange={e=>setMotion(e.target.value)}><option>Natürlich</option><option>Sanft & ruhig</option><option>Dynamisch</option><option>Action / schnell</option><option>Zeitlupe</option></select></div><div><label className="field-label">KAMERABEWEGUNG</label><select value={cameraMove} onChange={e=>setCameraMove(e.target.value)}><option>Cinematic Dolly</option><option>Tracking Shot</option><option>Orbit / 360°</option><option>Crane / Schwenk</option><option>Handkamera</option><option>Statische Kamera</option></select></div><div><label className="field-label">BEWEGUNGSINTENSITÄT</label><input type="range" min="0" max="100" defaultValue="55"/></div><div><label className="field-label">KAMERA-GESCHWINDIGKEIT</label><input type="range" min="0" max="100" defaultValue="45"/></div></div>}
        {activeTab==='camera' && <div className="tool-grid"><div><label className="field-label">BLICKWINKEL</label><select><option>Augenhöhe</option><option>Low Angle</option><option>High Angle</option><option>Vogelperspektive</option><option>Froschperspektive</option></select></div><div><label className="field-label">OBJEKTIV / BRENNWEITE</label><select><option>35 mm · Cinematic</option><option>18 mm · Weitwinkel</option><option>50 mm · Natürlich</option><option>85 mm · Portrait</option><option>Teleobjektiv</option><option>Makro</option></select></div><div><label className="field-label">SCHÄRFENTIEFE</label><select><option>Filmisch / Bokeh</option><option>Durchgehend scharf</option><option>Sehr geringe Tiefe</option></select></div><div><label className="field-label">KAMERASTABILITÄT</label><select><option>Stabilisiert</option><option>Leichte Handkamera</option><option>Dokumentarisch</option></select></div></div>}
        {activeTab==='look' && <div className="tool-grid"><div><label className="field-label">VISUELLER STIL</label><select><option>Fotorealistisch</option><option>Film / Kino</option><option>Anime</option><option>3D-Animation</option><option>Illustration</option><option>Dokumentarisch</option></select></div><div><label className="field-label">LICHTSTIMMUNG</label><select><option>Natürlich</option><option>Golden Hour</option><option>Neon / Nacht</option><option>Dramatisch</option><option>Soft Studio</option></select></div><div><label className="field-label">FARBLOOK</label><select><option>Neutral</option><option>Teal & Orange</option><option>Kühl</option><option>Warm</option><option>Monochrom</option></select></div><div><label className="field-label">DETAILGRAD</label><select value={quality} onChange={e=>setQuality(e.target.value)}><option>Standard</option><option>Hoch</option><option>Ultra</option></select></div></div>}
        {activeTab==='audio' && <div className="tool-grid"><div className="tool-feature"><Music2/><strong>Musik & Soundtrack</strong><span>Musikstil, Stimmung und Tempo festlegen</span><button onClick={()=>preview('Musikbibliothek')}>Musik auswählen</button></div><div className="tool-feature"><Mic/><strong>Voice-over & Sprache</strong><span>Sprecher, Sprache und Text vorbereiten</span><button onClick={()=>preview('Voice-over')}>Stimme konfigurieren</button></div><div className="tool-feature"><AudioLines/><strong>Soundeffekte</strong><span>Umgebungsgeräusche und Effekte planen</span><button onClick={()=>preview('Soundeffekte')}>Effekte hinzufügen</button></div></div>}
        {activeTab==='advanced' && <div className="tool-grid"><div><label className="field-label">BILDRATE</label><select value={fps} onChange={e=>setFps(e.target.value)}><option>24 FPS</option><option>25 FPS</option><option>30 FPS</option><option>50 FPS</option><option>60 FPS</option></select></div><div><label className="field-label">GENERIERUNGSQUALITÄT</label><select><option>Ausgewogen</option><option>Qualität priorisieren</option><option>Geschwindigkeit priorisieren</option></select></div><div><label className="field-label">NEGATIVE PROMPT</label><textarea className="tool-textarea" value={negativePrompt} onChange={e=>setNegativePrompt(e.target.value)} placeholder="Was soll im Video vermieden werden?"/></div><div><label className="field-label">SEED / REPRODUZIERBARKEIT</label><input placeholder="Automatisch oder feste Seed-ID"/></div></div>}
        <div className="tool-footer"><span>Aktuelle Auswahl: {motion} · {cameraMove} · {fps}</span><button onClick={()=>preview('Werkzeug-Einstellungen')}>Einstellungen übernehmen <ArrowUpRight size={14}/></button></div>
        {toolNotice && <div className="modal-notice">{toolNotice}</div>}
      </div>
    </section>

    <section className="workspace-section" id="storyboard">
      <div className="section-title"><div><div className="eyebrow"><Clapperboard size={13}/> SZENENPLANUNG</div><h2>Storyboard & Szenen</h2><p className="tool-intro">Plane längere Videos Szene für Szene und behalte den Ablauf im Blick.</p></div><button className="publish-button" onClick={()=>preview('Neue Szene')}><Plus size={15}/> Szene hinzufügen</button></div>
      <div className="scene-grid">{[1,2,3].map((n)=><div className="scene-card" key={n}><div className="scene-number">SZENE 0{n}</div><div className="scene-placeholder"><Film size={22}/><span>Bild / Clip Platzhalter</span></div><strong>{['Einführung & Establishing Shot','Hauptaktion & Bewegung','Abschluss & Übergang'][n-1]}</strong><small>{['0–5 Sek.','5–10 Sek.','10–15 Sek.'][n-1]}</small><button onClick={()=>preview('Szenenbearbeitung')}>Szene bearbeiten <ArrowUpRight size={13}/></button></div>)}</div>
      <div className="feature-row"><div><UserRoundPlus/><div><strong>Charakter-Konsistenz</strong><span>Figuren mit Referenzbildern und festen Merkmalen über Szenen hinweg erhalten.</span></div><button onClick={()=>preview('Charakterverwaltung')}>Verwalten</button></div><div><ImageIcon/><div><strong>Referenzbilder</strong><span>Bilder, Stilvorlagen und visuelle Vorgaben für deine Szenen sammeln.</span></div><button onClick={()=>preview('Referenzbilder')}>Hinzufügen</button></div></div>
    </section>

    <section className="workspace-section" id="projects">
      <div className="section-title"><div><div className="eyebrow"><FolderOpen size={13}/> WORKSPACE</div><h2>Meine Projekte</h2><p className="tool-intro">Entwürfe, fertige Videos und gespeicherte Szenen an einem Ort.</p></div><button className="publish-button" onClick={()=>preview('Neues Projekt')}><FolderPlus size={15}/> Neues Projekt</button></div>
      <div className="library-toolbar"><div className="search-field"><Search size={15}/><input value={projectSearch} onChange={e=>setProjectSearch(e.target.value)} placeholder="Projekte durchsuchen..."/></div><select><option>Zuletzt bearbeitet</option><option>Alphabetisch</option><option>Erstellungsdatum</option></select></div>
      <div className="project-empty"><div><FolderOpen size={25}/></div><strong>Noch keine Projekte gespeichert</strong><span>Deine Entwürfe und generierten Videos werden später hier automatisch gesammelt.</span><button onClick={()=>preview('Projekt erstellen')}>Erstes Projekt anlegen <Plus size={14}/></button></div>
    </section>

    <section className="workspace-section" id="assets">
      <div className="section-title"><div><div className="eyebrow"><ImageIcon size={13}/> ASSET-MANAGER</div><h2>Medienbibliothek</h2><p className="tool-intro">Verwalte Uploads, Referenzbilder, Audio und exportierte Dateien.</p></div><button className="publish-button" onClick={()=>preview('Datei-Upload')}><Upload size={15}/> Medien hochladen</button></div>
      <div className="asset-filters">{['Alle','Bilder','Videos','Audio','Referenzen'].map(v=><button className={assetFilter===v?'active':''} key={v} onClick={()=>setAssetFilter(v)}>{v}</button>)}</div>
      <div className="project-empty asset-empty"><div><FileVideo size={25}/></div><strong>Deine Medien erscheinen hier</strong><span>Der Upload und die sichere Dateispeicherung werden später mit dem Backend aktiviert.</span></div>
    </section>

    <section className="workspace-section" id="export">
      <div className="section-title"><div><div className="eyebrow"><Download size={13}/> AUSGABE</div><h2>Export & Teilen</h2><p className="tool-intro">Lege schon jetzt fest, welche Exportoptionen Zypher AI später anbieten soll.</p></div></div>
      <div className="export-grid"><div><label className="field-label">DATEIFORMAT</label><select><option>MP4 · H.264</option><option>MP4 · H.265</option><option>WebM</option><option>MOV</option></select></div><div><label className="field-label">AUFLÖSUNG</label><select><option>1080p · Full HD</option><option>720p · HD</option><option>1440p · 2K</option><option>2160p · 4K</option></select></div><div><label className="field-label">EXPORT-QUALITÄT</label><select><option>Hohe Qualität</option><option>Kleine Dateigröße</option><option>Maximale Qualität</option></select></div><div><label className="field-label">SICHTBARKEIT</label><select><option>Privat</option><option>Nur mit Link</option><option>Öffentlich in der Community</option></select></div></div>
      <button className="generate-button export-action" onClick={()=>preview('Export')}>Export-Einstellungen speichern <Download size={16}/></button>
    </section>

    <section className="workspace-section" id="settings">
      <div className="section-title"><div><div className="eyebrow"><Settings2 size={13}/> KONFIGURATION</div><h2>Einstellungen</h2><p className="tool-intro">Dein Konto, Datenschutz und deine persönlichen Studio-Vorgaben.</p></div></div>
      <div className="settings-layout"><div className="settings-menu">{['Profil','Konto & Login','Datenschutz','Benachrichtigungen','Darstellung','Sprache','Sicherheit'].map(v=><button className={settingsTab===v?'active':''} key={v} onClick={()=>setSettingsTab(v)}>{v}</button>)}</div><div className="settings-content"><strong>{settingsTab}</strong><p>Die Einstellungen für {settingsTab.toLowerCase()} werden hier verwaltet, sobald Konten und Backend angebunden sind.</p><div className="setting-placeholder"><LockKeyhole size={17}/> Noch nicht mit einem Benutzerkonto verbunden</div><button onClick={()=>preview(settingsTab+'-Einstellungen')}>Optionen öffnen <ArrowUpRight size={13}/></button></div></div>
    </section>

    <section className="workspace-section" id="help">
      <div className="section-title"><div><div className="eyebrow"><CircleHelp size={13}/> SUPPORT-CENTER</div><h2>Hilfe & Support</h2><p className="tool-intro">Antworten, Anleitungen und Kontaktmöglichkeiten für Zypher AI.</p></div></div>
      <div className="help-grid">{[['Erste Schritte','So erstellst du dein erstes KI-Video.'],['Prompt-Leitfaden','So formulierst du gute Video-Prompts.'],['Community-Regeln','Was erlaubt ist und was nicht.'],['Datenschutz & Sicherheit','Wie deine Projekte und Daten geschützt werden.']].map(([title,desc])=><button key={title} onClick={()=>preview(title)}><CircleHelp size={17}/><strong>{title}</strong><span>{desc}</span><ArrowUpRight size={13}/></button>)}</div>
    </section>
  </>
}
