import { createFileRoute } from "@tanstack/react-router";
import { VoxNarriva } from "@/components/nightstand";

export const Route = createFileRoute("/")({ component: Home });

function Home() {
  return <VoxNarriva />;
}
