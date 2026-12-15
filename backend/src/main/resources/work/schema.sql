-- A single active mandate per person/project. Current phase is the durable wake condition.
CREATE TABLE IF NOT EXISTS work_goal (
  id TEXT PRIMARY KEY, owner_id TEXT NOT NULL, project_id TEXT NOT NULL,
  agent_id TEXT NOT NULL, mode TEXT NOT NULL CHECK(mode IN ('A','B','C','D')),
  objective TEXT NOT NULL, source_session TEXT,
  phase TEXT NOT NULL CHECK(phase IN ('discover','execute','verify','waiting','done')),
  paused INTEGER NOT NULL DEFAULT 0, version INTEGER NOT NULL DEFAULT 0,
  lease_id TEXT, lease_until INTEGER, next_at INTEGER NOT NULL, error TEXT,
  direction TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS work_active ON work_goal(owner_id,project_id) WHERE phase <> 'done';
CREATE INDEX IF NOT EXISTS work_wake ON work_goal(agent_id,paused,next_at);

-- One deliverable per stage. The previous stage can already be done while the successor waits.
CREATE TABLE IF NOT EXISTS work_item (
  id INTEGER PRIMARY KEY AUTOINCREMENT, goal_id TEXT NOT NULL REFERENCES work_goal(id),
  title TEXT NOT NULL, reason TEXT NOT NULL, plan TEXT NOT NULL, criteria TEXT NOT NULL,
  status TEXT NOT NULL, report TEXT, evidence TEXT, review TEXT,
  revisions INTEGER NOT NULL DEFAULT 0, source_digest TEXT NOT NULL,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS work_items ON work_item(goal_id,id);

CREATE TABLE IF NOT EXISTS work_decision (
  id INTEGER PRIMARY KEY AUTOINCREMENT, goal_id TEXT NOT NULL REFERENCES work_goal(id),
  kind TEXT NOT NULL, question TEXT NOT NULL, recommendation TEXT NOT NULL,
  answer TEXT, note TEXT, created_at INTEGER NOT NULL, answered_at INTEGER
);
CREATE UNIQUE INDEX IF NOT EXISTS work_pending ON work_decision(goal_id) WHERE answer IS NULL;
CREATE INDEX IF NOT EXISTS work_answers ON work_decision(goal_id,id);

CREATE TABLE IF NOT EXISTS work_attempt (
  id TEXT PRIMARY KEY, goal_id TEXT NOT NULL REFERENCES work_goal(id), phase TEXT NOT NULL,
  task_id INTEGER, status TEXT NOT NULL, started_at INTEGER NOT NULL, finished_at INTEGER
);
CREATE INDEX IF NOT EXISTS work_attempts ON work_attempt(goal_id,started_at);

-- Opt-in authority, pinned to a specific IDE binding. A pending request survives an expired lease.
CREATE TABLE IF NOT EXISTS work_coding (
  goal_id TEXT PRIMARY KEY REFERENCES work_goal(id), repository_id TEXT NOT NULL,
  command TEXT NOT NULL, auto_apply INTEGER NOT NULL, pending_key TEXT
);
CREATE TABLE IF NOT EXISTS work_code_run (
  id INTEGER PRIMARY KEY AUTOINCREMENT, goal_id TEXT NOT NULL REFERENCES work_goal(id),
  item_id INTEGER REFERENCES work_item(id), run_id TEXT NOT NULL UNIQUE, artifact_hash TEXT,
  validation TEXT, verdict TEXT
);
CREATE INDEX IF NOT EXISTS work_code_history ON work_code_run(goal_id,id);

-- An explicit recipient, never a title lookup. Keep old routes for read-only history.
CREATE TABLE IF NOT EXISTS work_channel (
  id INTEGER PRIMARY KEY AUTOINCREMENT, goal_id TEXT NOT NULL REFERENCES work_goal(id),
  session_id TEXT NOT NULL, scope INTEGER NOT NULL, active INTEGER NOT NULL DEFAULT 1
);
CREATE UNIQUE INDEX IF NOT EXISTS work_recipient ON work_channel(goal_id) WHERE active=1;
CREATE INDEX IF NOT EXISTS work_session ON work_channel(session_id);
-- Stage the immutable card in the same transaction as the state change.
CREATE TABLE IF NOT EXISTS work_notice (
  id INTEGER PRIMARY KEY AUTOINCREMENT, channel_id INTEGER NOT NULL REFERENCES work_channel(id),
  event_key TEXT NOT NULL, decision_id INTEGER REFERENCES work_decision(id),
  payload TEXT NOT NULL, message_id INTEGER UNIQUE, discarded INTEGER NOT NULL DEFAULT 0,
  UNIQUE(channel_id,event_key)
);
CREATE INDEX IF NOT EXISTS work_unsent ON work_notice(id) WHERE message_id IS NULL AND discarded=0;

-- Explicit "answer and advance" survives a busy agent. Only the exact answered version may run.
CREATE TABLE IF NOT EXISTS work_reply_run (
  goal_id TEXT PRIMARY KEY REFERENCES work_goal(id), version INTEGER NOT NULL
);

-- Backfill pre-unification stages once. Preserve delivery timestamps, never invent user focus time.
INSERT OR IGNORE INTO personal_todo(id,owner_id,title,note,project_id,project_name,state,
                                   completed_at,closed_at,created_at,updated_at)
SELECT 'work:'||g.id||':'||i.id,g.owner_id,i.title,i.reason,g.project_id,p.name,
       CASE i.status WHEN 'done' THEN 'done' WHEN 'dropped' THEN 'dropped'
                     WHEN 'candidate' THEN 'idea' ELSE 'doing' END,
       CASE WHEN i.status='done' THEN i.updated_at END,
       CASE WHEN i.status IN ('done','dropped') THEN i.updated_at END,i.created_at,i.updated_at
FROM work_item i JOIN work_goal g ON g.id=i.goal_id JOIN project p ON p.id=g.project_id
WHERE NOT EXISTS (SELECT 1 FROM todo_work w WHERE w.goal_id=g.id AND w.item_id=i.id);

INSERT OR IGNORE INTO todo_session(session_id,todo_id,scope)
SELECT c.session_id,t.id,c.scope FROM work_item i JOIN work_goal g ON g.id=i.goal_id
JOIN personal_todo t ON t.id='work:'||g.id||':'||i.id AND t.owner_id=g.owner_id
JOIN work_channel c ON c.goal_id=g.id AND c.active=1 JOIN hub_session s ON s.id=c.session_id
WHERE NOT EXISTS (SELECT 1 FROM todo_work w WHERE w.goal_id=g.id AND w.item_id=i.id);

INSERT OR IGNORE INTO todo_work(goal_id,item_id,todo_id,delegated,active)
SELECT g.id,i.id,t.id,0,i.status NOT IN ('done','dropped') AND g.phase<>'done'
FROM work_item i JOIN work_goal g ON g.id=i.goal_id
JOIN personal_todo t ON t.id='work:'||g.id||':'||i.id AND t.owner_id=g.owner_id;
