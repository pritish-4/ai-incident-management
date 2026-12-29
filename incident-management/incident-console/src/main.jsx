import React, { useCallback, useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { alertPath, alertRef, apply, consoleUrl, identity, incidentPath, request } from './api'
import './styles.css'

const severityOptions = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL']
const time = value => value ? new Date(value).toLocaleString() : '—'
const label = value => value.toLowerCase().replaceAll('_', ' ')
const episodeKey = alert => `${alert.fingerprint}/${alert.startsAt}`

function useResource(load, revision) {
  const [result, setResult] = useState({})
  useEffect(() => {
    const controller = new AbortController()
    setResult(previous => ({ load, data: previous.load === load ? previous.data : undefined, loading: true }))
    load(controller.signal).then(
      data => { if (!controller.signal.aborted) setResult({ load, data }) },
      error => { if (!controller.signal.aborted) setResult({ load, error }) },
    )
    return () => controller.abort()
  }, [load, revision])
  return result.load === load ? result : { loading: true }
}

function ErrorNote({ error }) {
  if (!error) return null
  return <div className="message error" role="alert">
    {error.message}
    {error.status === 401 && <button onClick={() => identity.login({ redirectUri: consoleUrl })}>Sign in</button>}
  </div>
}

function Badge({ value }) {
  return <span className={`badge ${value.toLowerCase().replaceAll('_', '-')}`}>{label(value)}</span>
}

function CreateIncident({ alert, locked, run, openIncident }) {
  const attempt = useRef(null)
  const [title, setTitle] = useState('')
  const [severity, setSeverity] = useState('MEDIUM')

  function submit(event) {
    event.preventDefault()
    const body = { title: title.trim(), severity }
    if (!body.title) return
    if (alert) body.alert = alertRef(alert)
    const payload = JSON.stringify(body)
    if (attempt.current?.payload !== payload) {
      attempt.current = { payload, key: crypto.randomUUID() }
    }
    run(async () => {
      const incident = await request('/incidents', { method: 'POST', body, key: attempt.current.key })
      attempt.current = null
      setTitle('')
      openIncident(incident.incidentId)
    })
  }

  return <form onSubmit={submit} className="fields">
    <label>Title<input value={title} maxLength={120} onChange={event => setTitle(event.target.value)} required /></label>
    <label><span id="incident-severity-label">Severity</span>
      <select aria-labelledby="incident-severity-label" value={severity} onChange={event => setSeverity(event.target.value)}>
      {severityOptions.map(value => <option key={value}>{value}</option>)}
    </select></label>
    <button className="primary" disabled={locked || !title.trim()}>Declare incident</button>
  </form>
}

function AlertDetails({ alert, incidents, actions }) {
  const [reason, setReason] = useState('DUPLICATE')
  const [target, setTarget] = useState('')
  const { locked, run, openIncident } = actions
  const open = incidents.filter(incident => incident.status === 'OPEN')
  const validTarget = open.some(incident => incident.incidentId === target)

  return <>
    <div className="detail-heading">
      <div><p className="eyebrow">{alert.service || 'Monitoring'}</p><h2>{alert.alertName}</h2></div>
      <Badge value={alert.status} />
    </div>
    <dl className="facts">
      <div><dt>Triage</dt><dd><Badge value={alert.triage.status} /></dd></div>
      <div><dt>Started</dt><dd>{time(alert.startsAt)}</dd></div>
      <div><dt>Severity</dt><dd>{alert.severity || '—'}</dd></div>
      <div><dt>Fingerprint</dt><dd className="mono">{alert.fingerprint}</dd></div>
    </dl>
    {alert.triage.status === 'NEW' && <button className="primary" disabled={locked}
      onClick={() => run(() => apply(alertPath(alert, '/acknowledgement')))}>Acknowledge alert</button>}
    {alert.triage.status === 'DISMISSED' && <p>Dismissed as {label(alert.triage.dismissalReason)}.</p>}
    {alert.triage.status === 'ACKNOWLEDGED' && <>
      <section className="detail-section">
        <h3>Declare an incident</h3>
        <CreateIncident alert={alert} {...actions} />
      </section>
      <section className="detail-section">
        <h3>Link to an open incident</h3>
        {open.length ? <form className="fields" onSubmit={event => {
          event.preventDefault()
          if (!validTarget) return
          run(async () => {
            await apply(`${incidentPath(target)}/alerts/${encodeURIComponent(alert.fingerprint)}?${new URLSearchParams({ startsAt: alert.startsAt })}`)
            openIncident(target)
          })
        }}>
          <label><span id="link-incident-label">Incident</span>
            <select aria-labelledby="link-incident-label" required value={target} onChange={event => setTarget(event.target.value)}>
            <option value="">Choose an incident</option>
            {open.map(incident => <option key={incident.incidentId} value={incident.incidentId}>{incident.title}</option>)}
          </select></label>
          <button disabled={locked || !validTarget}>Link alert</button>
        </form> : <p>No recent open incidents available.</p>}
      </section>
      <section className="detail-section">
        <h3>Dismiss alert</h3>
        <form className="fields" onSubmit={event => {
          event.preventDefault()
          run(() => apply(alertPath(alert, '/dismissal', { reason })))
        }}>
          <label><span id="dismissal-reason-label">Reason</span>
            <select aria-labelledby="dismissal-reason-label" value={reason} onChange={event => setReason(event.target.value)}>
            {['DUPLICATE', 'EXPECTED', 'NO_ACTION_NEEDED'].map(value => <option key={value} value={value}>{label(value)}</option>)}
          </select></label>
          <button disabled={locked}>Dismiss alert</button>
        </form>
      </section>
    </>}
  </>
}

function Timeline({ path, revision }) {
  const load = useCallback(signal => request(`${path}/timeline?limit=50`, { signal }), [path])
  const { data, loading, error } = useResource(load, revision)
  return <section className="detail-section">
    <h3>Timeline</h3>
    <ErrorNote error={error} />
    {loading && <p>Loading timeline…</p>}
    {data && <TimelineEntries key={data.at(-1)?.eventId ?? 0} path={path} firstPage={data} />}
  </section>
}

function TimelineEntries({ path, firstPage }) {
  const [extraPages, setExtraPages] = useState([])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState(null)
  const last = extraPages.at(-1) || firstPage
  async function more() {
    setLoading(true)
    setError(null)
    try {
      const page = await request(`${path}/timeline?limit=50&after=${last.at(-1).eventId}`)
      setExtraPages(current => [...current, page])
    } catch (failure) {
      setError(failure)
    } finally {
      setLoading(false)
    }
  }
  return <>
    <ol className="timeline">
      {[firstPage, ...extraPages].flat().map(entry => <li key={entry.eventId}>
        <span className="event">{label(entry.type)}</span>
        <time dateTime={entry.occurredAt}>{time(entry.occurredAt)}</time>
        {entry.alert && <p className="mono">{entry.alert.fingerprint} · {time(entry.alert.startsAt)}</p>}
        {entry.assignedTeam && <p>{entry.assignedTeam}</p>}
        {entry.impactSummary && <p>{entry.impactSummary}</p>}
        {entry.responseItem && <p>{entry.responseItem.summary} · {label(entry.responseItem.status)}</p>}
      </li>)}
    </ol>
    <ErrorNote error={error} />
    {last.length === 50 && <button disabled={loading} onClick={more}>{loading ? 'Loading…' : 'Load more events'}</button>}
  </>
}

function Recommendation({ path, open, commander, actions, revision }) {
  const endpoint = `${path}/commander-recommendation`
  const load = useCallback(async signal => {
    try {
      return await request(endpoint, { signal })
    } catch (failure) {
      if (failure.status !== 404) throw failure
      return null
    }
  }, [endpoint])
  const { data, loading, error } = useResource(load, revision)
  const [feedback, setFeedback] = useState('')
  const { locked, run } = actions

  return <section className="detail-section">
    <h3>Commander recommendation</h3>
    <ErrorNote error={error} />
    {loading && <p>Loading recommendation…</p>}
    {data === null && <>
      <p role="status">{feedback || 'No recommendation recorded.'}</p>
      {open && <button disabled={locked} onClick={() => run(async () => {
        const result = await apply(endpoint)
        setFeedback(result ? '' : 'The incident does not currently meet the recommendation rules.')
      })}>Evaluate incident</button>}
    </>}
    {data && <>
      <p>{data.reason}</p>
      <p className="muted">{data.evidence.linkedAlertCount} linked alerts · {time(data.recommendedAt)}</p>
      {data.decision ? <Badge value={data.decision} /> : open && commander && <div className="actions">
        <button className="primary" disabled={locked}
          onClick={() => run(() => apply(`${endpoint}/decision`, { decision: 'APPROVED' }))}>Approve</button>
        <button disabled={locked}
          onClick={() => run(() => apply(`${endpoint}/decision`, { decision: 'DISMISSED' }))}>Dismiss recommendation</button>
      </div>}
    </>}
  </section>
}

function Investigation({ path }) {
  const [result, setResult] = useState({})
  const activeRequest = useRef(null)
  useEffect(() => () => activeRequest.current?.abort(), [])

  async function investigate() {
    if (activeRequest.current) return
    const controller = new AbortController()
    activeRequest.current = controller
    setResult({ loading: true })
    try {
      const data = await request(`${path}/investigation`, { method: 'POST', signal: controller.signal })
      if (!controller.signal.aborted) setResult({ data })
    } catch (error) {
      if (!controller.signal.aborted) setResult({ error })
    } finally {
      activeRequest.current = null
    }
  }

  const { data, error, loading } = result
  return <section className="detail-section">
    <h3>Investigation</h3>
    <button disabled={loading} onClick={investigate}>{data ? 'Investigate again' : 'Investigate incident'}</button>
    {loading && <p role="status">Checking incident evidence…</p>}
    <ErrorNote error={error} />
    {data && <>
      <p>{data.hypothesis}</p>
      <p><strong>Suggested check</strong> {data.nextAction}</p>
      <p className="muted">Investigated {time(data.generatedAt)}</p>
      <details open={data.citations.length > 0}>
        <summary>Evidence ({data.evidence.length})</summary>
        <ul>
          {data.evidence.map(entry => <li key={entry.id}>
            {data.citations.includes(entry.id) && <strong>Cited </strong>}
            {entry.id} · {entry.observation} · {time(entry.at)}
            {entry.alert && <> · {entry.alert.fingerprint}</>}
          </li>)}
        </ul>
      </details>
      <details open>
        <summary>Limitations</summary>
        <ul>{data.limitations.map(gap => <li key={gap}>{gap}</li>)}</ul>
      </details>
    </>}
  </section>
}

function IncidentDetails({ id, revision, actions, commander }) {
  const path = incidentPath(id)
  const load = useCallback(signal => request(path, { signal }), [path])
  const { data: incident, loading, error } = useResource(load, revision)
  const [confirming, setConfirming] = useState(false)
  if (!incident) return <><ErrorNote error={error} />{loading && <p>Loading incident…</p>}</>

  const open = incident.status === 'OPEN'
  return <>
    <div className="detail-heading"><h2>{incident.title}</h2><Badge value={incident.status} /></div>
    <dl className="facts">
      <div><dt>Severity</dt><dd><Badge value={incident.severity} /></dd></div>
      <div><dt>Opened</dt><dd>{time(incident.createdAt)}</dd></div>
      <div><dt>Owning team</dt><dd>{incident.assignedTeam || 'Unassigned'}</dd></div>
      <div><dt>Resolved</dt><dd>{time(incident.resolvedAt)}</dd></div>
    </dl>
    {incident.impactSummary && <p>{incident.impactSummary}</p>}
    {open && (confirming ? <div className="message">
      <p>Resolve this incident after you have verified recovery.</p>
      <div className="actions">
        <button className="primary" disabled={actions.locked} onClick={() => actions.run(async () => {
          await apply(`${path}/resolution`)
          setConfirming(false)
        })}>Confirm resolution</button>
        <button disabled={actions.locked} onClick={() => setConfirming(false)}>Cancel</button>
      </div>
    </div> : <button disabled={actions.locked} onClick={() => setConfirming(true)}>Resolve incident</button>)}
    <Recommendation {...{ path, open, commander, actions, revision }} />
    <Investigation path={path} />
    <Timeline path={path} revision={revision} />
  </>
}

function Workspace({ commander }) {
  const [view, setView] = useState('alerts')
  const [triage, setTriage] = useState('')
  const [source, setSource] = useState('')
  const [selectedAlert, setSelectedAlert] = useState(null)
  const [selectedIncident, setSelectedIncident] = useState(null)
  const [declaring, setDeclaring] = useState(false)
  const [revision, setRevision] = useState(0)
  const [locked, setLocked] = useState(false)
  const [actionError, setActionError] = useState(null)
  const active = useRef(false)
  const refresh = () => setRevision(value => value + 1)

  const loadAlerts = useCallback(signal => {
    const query = new URLSearchParams({ limit: '100' })
    if (triage) query.set('triageStatus', triage)
    if (source) query.set('status', source)
    return request(`/alerts?${query}`, { signal })
  }, [triage, source])
  const loadIncidents = useCallback(signal => request('/incidents?limit=100', { signal }), [])
  const loadSelected = useCallback(signal => selectedAlert ? request(alertPath(selectedAlert), { signal }) : Promise.resolve(null), [selectedAlert])
  const alerts = useResource(loadAlerts, revision)
  const incidents = useResource(loadIncidents, revision)
  const episode = useResource(loadSelected, revision)

  function openIncident(id) {
    setSelectedIncident(id)
    setDeclaring(false)
    setView('incidents')
  }

  async function run(action) {
    if (active.current) return
    active.current = true
    setLocked(true)
    setActionError(null)
    try {
      await action()
      refresh()
    } catch (failure) {
      setActionError(failure)
    } finally {
      active.current = false
      setLocked(false)
    }
  }

  function choose(change) {
    setActionError(null)
    change()
  }

  const actions = { run, locked, openIncident }
  const alert = episode.data && selectedAlert && episodeKey(episode.data) === episodeKey(selectedAlert) ? episode.data : null
  const list = view === 'alerts' ? alerts : incidents

  return <>
    <header className="topbar">
      <div className="brand"><span aria-hidden="true" className="brand-dot" />Incident Console</div>
      <nav aria-label="Workspace">
        <button className={view === 'alerts' ? 'current' : ''} aria-pressed={view === 'alerts'} disabled={locked}
          onClick={() => choose(() => setView('alerts'))}>Alert inbox</button>
        <button className={view === 'incidents' ? 'current' : ''} aria-pressed={view === 'incidents'} disabled={locked}
          onClick={() => choose(() => setView('incidents'))}>Incidents</button>
      </nav>
      <div className="account"><span>{identity.tokenParsed.preferred_username || 'Operator'}</span>
        <button onClick={() => identity.logout({ redirectUri: consoleUrl })}>Sign out</button></div>
    </header>
    <main className="workspace">
      <div className="page-heading">
        <h1>{view === 'alerts' ? 'Alert inbox' : 'Incidents'}</h1>
        <div className="actions">
          <button disabled={locked} onClick={refresh}>Refresh</button>
          {view === 'incidents' && <button disabled={locked} className="primary"
            onClick={() => choose(() => { setDeclaring(true); setSelectedIncident(null) })}>Declare incident</button>}
        </div>
      </div>
      <div className="columns">
        <section className="panel list-panel" aria-label={view === 'alerts' ? 'Recent alerts' : 'Recent incidents'}>
          {view === 'alerts' && <div className="filters">
            <label><span id="source-filter-label">Source status</span>
              <select aria-labelledby="source-filter-label" value={source} onChange={event => setSource(event.target.value)}>
              <option value="">All statuses</option><option>FIRING</option><option>RESOLVED</option>
            </select></label>
            <label><span id="triage-filter-label">Triage</span>
              <select aria-labelledby="triage-filter-label" value={triage} onChange={event => setTriage(event.target.value)}>
              <option value="">All triage states</option><option>NEW</option><option>ACKNOWLEDGED</option><option>DISMISSED</option>
            </select></label>
          </div>}
          <ErrorNote error={list.error} />
          {list.loading && !list.data && <p className="list-note" role="status">Loading…</p>}
          {list.data?.length === 0 && <p className="list-note">No {view} found.</p>}
          <ul className="rows">
            {view === 'alerts' && alerts.data?.map(item => <li key={episodeKey(item)}>
              <button disabled={locked} className="row" aria-pressed={selectedAlert && episodeKey(selectedAlert) === episodeKey(item)}
                onClick={() => choose(() => setSelectedAlert(alertRef(item)))}>
                <span><strong>{item.alertName}</strong><small>{item.service || 'Monitoring'} · {time(item.startsAt)}</small></span>
                <span className="row-badges"><Badge value={item.status} /><Badge value={item.triage.status} /></span>
              </button>
            </li>)}
            {view === 'incidents' && incidents.data?.map(item => <li key={item.incidentId}>
              <button disabled={locked} className="row" aria-pressed={selectedIncident === item.incidentId}
                onClick={() => choose(() => openIncident(item.incidentId))}>
                <span><strong>{item.title}</strong><small>{item.assignedTeam || 'Unassigned'} · {time(item.createdAt)}</small></span>
                <span className="row-badges"><Badge value={item.severity} /><Badge value={item.status} /></span>
              </button>
            </li>)}
          </ul>
        </section>
        <section className="panel detail" aria-label="Selected record">
          <ErrorNote error={actionError} />
          {view === 'alerts' && <>
            <ErrorNote error={episode.error || incidents.error} />
            {selectedAlert ? alert
              ? <AlertDetails key={episodeKey(alert)} alert={alert} incidents={incidents.data || []} actions={actions} />
              : episode.loading && <p role="status">Loading alert…</p>
              : <p className="empty">Select an alert to start triage.</p>}
          </>}
          {view === 'incidents' && (declaring ? <><h2>Declare an incident</h2><CreateIncident {...actions} /></>
            : selectedIncident ? <IncidentDetails key={selectedIncident} id={selectedIncident} {...{ revision, actions, commander }} />
              : <p className="empty">Select an incident to review its response and timeline.</p>)}
        </section>
      </div>
    </main>
  </>
}

const root = createRoot(document.getElementById('root'))
root.render(<main className="auth-panel" role="status">Connecting to Keycloak…</main>)
identity.init({
  onLoad: 'login-required',
  pkceMethod: 'S256',
  redirectUri: consoleUrl,
}).then(authenticated => {
  if (!authenticated) {
    root.render(<main className="auth-panel"><h1>Incident Console</h1>
      <button className="primary" onClick={() => identity.login({ redirectUri: consoleUrl })}>Sign in</button></main>)
    return
  }
  const roles = identity.tokenParsed.incident_roles
  const commander = Array.isArray(roles) && roles.includes('incident-commander')
  if (!commander && !(Array.isArray(roles) && roles.includes('incident-operator'))) {
    root.render(<main className="auth-panel"><h1>Access unavailable</h1><p>Your account needs an incident role.</p>
      <button onClick={() => identity.logout({ redirectUri: consoleUrl })}>Sign out</button></main>)
    return
  }
  root.render(<Workspace commander={commander} />)
}).catch(() => {
  root.render(<main className="auth-panel"><h1>Sign-in unavailable</h1><p>Check that the local Keycloak realm is running.</p>
    <button onClick={() => window.location.replace(consoleUrl)}>Try again</button></main>)
})
