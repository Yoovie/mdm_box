import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import { Layout } from '@/components/Layout'
import { MetamodelPage } from '@/pages/MetamodelPage'
import { RecordsPage } from '@/pages/RecordsPage'
import { CreateRequestPage } from '@/pages/CreateRequestPage'
import { ImportPage } from '@/pages/ImportPage'
import { OutboxPage } from '@/pages/OutboxPage'

export default function App() {
  return <BrowserRouter><Routes><Route element={<Layout />}>
    <Route index element={<Navigate to="/metamodel" replace />} />
    <Route path="/metamodel" element={<MetamodelPage />} />
    <Route path="/records" element={<RecordsPage />} />
    <Route path="/create-request" element={<CreateRequestPage />} />
    <Route path="/import" element={<ImportPage />} />
    <Route path="/outbox" element={<OutboxPage />} />
    <Route path="*" element={<Navigate to="/metamodel" replace />} />
  </Route></Routes></BrowserRouter>
}
