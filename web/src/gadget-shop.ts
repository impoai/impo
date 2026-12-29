import { useQuery } from "@tanstack/react-query";
import { interfaceLanguage } from "./i18n/runtime";

const address = "https://impo.ai/gadgets/shop/v1.json";

export type ShopProduct = { name: string; summary: string; price: string; seller: string; image: string; url: string };

const text = (value: unknown) => (typeof value === "string" ? value.trim() : "");
const isHttps = (value: string) => URL.canParse(value) && new URL(value).protocol === "https:";
const showsIn = (languages: unknown, language: string) =>
  Array.isArray(languages) && languages.some((entry) => {
    const prefix = text(entry).toLowerCase();
    return !!prefix && (language === prefix || language.startsWith(`${prefix}-`));
  });

export function shopProducts(catalog: unknown, language: string): ShopProduct[] {
  const products = (catalog as { products?: unknown } | null)?.products;
  if (!Array.isArray(products)) return [];
  return products.flatMap((entry: Record<string, unknown> | null) => {
    const name = text(entry?.name);
    const image = text(entry?.image);
    const url = text(entry?.url);
    if (!name || !isHttps(image) || !isHttps(url) || !showsIn(entry?.languages, language.toLowerCase())) return [];
    return [{ name, summary: text(entry?.summary), price: text(entry?.price), seller: text(entry?.seller), image, url }];
  });
}

export function useShopProducts(wanted: boolean): ShopProduct[] {
  const language = interfaceLanguage();
  const chinese = language.startsWith("zh");
  const { data } = useQuery({
    queryKey: ["gadget-shop"],
    enabled: wanted && chinese,
    staleTime: 600_000,
    queryFn: async ({ signal }): Promise<unknown> => {
      const response = await fetch(address, { signal, credentials: "omit" });
      if (!response.ok) throw new Error(`Gadget shop ${response.status}`);
      return response.json();
    },
  });
  return wanted && chinese ? shopProducts(data, language) : [];
}
