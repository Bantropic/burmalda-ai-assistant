import asyncio
import json
import uuid
from contextlib import asynccontextmanager
from fastapi import FastAPI, Request, Response
from fastapi.responses import StreamingResponse


class OzonSession:
    """Оборачивает процесс Ozon MCP. Один reader — все потребители через очереди."""

    def __init__(self, proc: asyncio.subprocess.Process):
        self.proc = proc
        self._pending: dict[str, asyncio.Future] = {}
        self._sse_queue: asyncio.Queue = asyncio.Queue()
        self._reader_task = asyncio.create_task(self._reader_loop())

    async def _reader_loop(self):
        """Единственный читатель stdout. Распределяет сообщения по потребителям."""
        try:
            while self.proc.returncode is None:
                line = await self.proc.stdout.readline()
                if not line:
                    break
                try:
                    msg = json.loads(line.decode("utf-8"))
                except json.JSONDecodeError:
                    continue

                msg_id = msg.get("id")
                if msg_id is not None and msg_id in self._pending:
                    future = self._pending.pop(msg_id)
                    if not future.done():
                        future.set_result(msg)
                else:
                    await self._sse_queue.put(msg)
        except Exception as e:
            for future in self._pending.values():
                if not future.done():
                    future.set_exception(e)
            self._pending.clear()

    async def send_and_receive(self, message: dict, timeout: float = 90.0) -> dict | None:
        if self.proc.returncode is not None:
            return None

        msg_id = message.get("id")
        if msg_id is None:
            line = json.dumps(message) + "\n"
            self.proc.stdin.write(line.encode("utf-8"))
            await self.proc.stdin.drain()
            return None

        loop = asyncio.get_event_loop()
        future = loop.create_future()
        self._pending[msg_id] = future

        try:
            line = json.dumps(message) + "\n"
            self.proc.stdin.write(line.encode("utf-8"))
            await self.proc.stdin.drain()

            return await asyncio.wait_for(future, timeout=timeout)
        except asyncio.TimeoutError:
            self._pending.pop(msg_id, None)
            return None
        except Exception:
            self._pending.pop(msg_id, None)
            return None

    def sse_queue(self) -> asyncio.Queue:
        return self._sse_queue

    def is_alive(self) -> bool:
        return self.proc.returncode is None


sessions: dict[str, OzonSession] = {}


async def start_ozon_process() -> OzonSession:
    proc = await asyncio.create_subprocess_exec(
        "docker", "run", "-i", "--rm", "--init", "--shm-size=1g",
        "ozon-customer-mcp:latest",
        stdin=asyncio.subprocess.PIPE,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    session = OzonSession(proc)
    await asyncio.sleep(5.0) 
    return session


@asynccontextmanager
async def lifespan(app: FastAPI):
    yield
    for session in sessions.values():
        session._reader_task.cancel()
        if session.is_alive():
            session.proc.terminate()
            try:
                await asyncio.wait_for(session.proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                session.proc.kill()


app = FastAPI(lifespan=lifespan)


@app.post("/mcp")
async def mcp_post(request: Request):
    body = await request.json()

    session_id = request.headers.get("Mcp-Session-Id")

    if not session_id or session_id not in sessions:
        session_id = str(uuid.uuid4())
        sessions[session_id] = await start_ozon_process()

    session = sessions[session_id]
    response = await session.send_and_receive(body)

    if response is None:
        return Response(status_code=500, content="Process died or timeout")

    return Response(
        content=json.dumps(response),
        media_type="application/json",
        headers={"Mcp-Session-Id": session_id},
    )


@app.get("/mcp")
async def mcp_get(request: Request):
    session_id = request.headers.get("Mcp-Session-Id")

    if not session_id or session_id not in sessions:
        return Response(status_code=404, content="Session not found")

    session = sessions[session_id]
    queue = session.sse_queue()

    async def event_stream():
        try:
            while session.is_alive():
                msg = await queue.get()
                yield f"data: {json.dumps(msg)}\n\n"
        except asyncio.CancelledError:
            pass
        except Exception as e:
            yield f"data: {json.dumps({'error': str(e)})}\n\n"

    return StreamingResponse(
        event_stream(),
        media_type="text/event-stream",
        headers={"Mcp-Session-Id": session_id},
    )


@app.delete("/mcp")
async def mcp_delete(request: Request):
    session_id = request.headers.get("Mcp-Session-Id")

    if session_id and session_id in sessions:
        session = sessions.pop(session_id)
        session._reader_task.cancel()
        if session.is_alive():
            session.proc.terminate()
            try:
                await asyncio.wait_for(session.proc.wait(), timeout=5.0)
            except asyncio.TimeoutError:
                session.proc.kill()

    return Response(status_code=200)