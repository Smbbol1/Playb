import { createFileRoute } from "@tanstack/react-router";

export const Route = createFileRoute("/")({
  head: () => ({ meta: [{ title: "Hola" }, { name: "description", content: "Pantalla verde que dice hola" }] }),
  component: Index,
});

function Index() {
  return (
    <main className="flex min-h-screen items-center justify-center bg-green-600">
      <h1 className="text-6xl font-bold text-white">hola</h1>
    </main>
  );
}
